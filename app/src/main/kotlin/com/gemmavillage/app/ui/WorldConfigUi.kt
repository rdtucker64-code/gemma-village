package com.gemmavillage.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.gemmavillage.core.config.BodyRuleConfig
import com.gemmavillage.core.config.BodyRuleToggles
import com.gemmavillage.core.config.ItemSize
import com.gemmavillage.core.config.Phenomenon
import com.gemmavillage.core.config.PhenomenonNames
import com.gemmavillage.core.config.PromptConfig
import com.gemmavillage.core.config.SizeRules
import com.gemmavillage.core.config.ThingNames
import com.gemmavillage.core.config.WeatherFrequencies
import com.gemmavillage.core.config.WorldConfig
import com.gemmavillage.core.config.WorldGenConfig
import com.gemmavillage.core.world.BodySensations
import com.gemmavillage.core.world.ItemKind
import com.gemmavillage.core.world.itemLabel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.roundToInt

/** Collapsible menu used by the world creation screen. */
@Composable
fun CreationSection(
    title: String,
    subtitle: String,
    expanded: Boolean,
    enabled: Boolean = true,
    onToggle: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(enabled = enabled, onClick = onToggle)
                    .padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    if (expanded) "▾" else "▸",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(end = 8.dp),
                )
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text(
                        subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (expanded) {
                Spacer(Modifier.height(2.dp))
                content()
            }
        }
    }
}

@Composable
fun ConfigTextField(
    label: String,
    value: String,
    enabled: Boolean,
    singleLine: Boolean = true,
    supporting: String? = null,
    onChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = singleLine,
        enabled = enabled,
        supportingText = supporting?.let { { Text(it, style = MaterialTheme.typography.bodySmall) } },
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
fun ConfigNumberField(
    label: String,
    value: Int,
    enabled: Boolean,
    onChange: (Int) -> Unit,
) {
    var text by remember { mutableStateOf(value.toString()) }
    LaunchedEffect(value) {
        if (text.toIntOrNull() != value) text = value.toString()
    }
    OutlinedTextField(
        value = text,
        onValueChange = { raw ->
            val clean = buildString {
                raw.forEachIndexed { index, ch ->
                    if (ch.isDigit() || (ch == '-' && index == 0)) append(ch)
                }
            }.take(6)
            text = clean
            clean.toIntOrNull()?.let(onChange)
        },
        label = { Text(label) },
        singleLine = true,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
fun ConfigSliderRow(
    label: String,
    valueText: String,
    value: Float,
    min: Float,
    max: Float,
    enabled: Boolean,
    steps: Int = 0,
    onChange: (Float) -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        Text("$label: $valueText", style = MaterialTheme.typography.bodySmall)
        if (min < max) {
            Slider(
                value = value.coerceIn(min, max),
                onValueChange = onChange,
                valueRange = min..max,
                steps = steps.coerceAtLeast(0),
                enabled = enabled,
            )
        }
    }
}

@Composable
fun ChoiceRow(
    label: String,
    options: List<Pair<String, String>>,
    selected: String,
    enabled: Boolean,
    onSelect: (String) -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        Text(label, style = MaterialTheme.typography.bodySmall)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            for ((value, text) in options) {
                if (value == selected) {
                    Button(
                        onClick = { onSelect(value) },
                        enabled = enabled,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    ) { Text(text, maxLines = 1) }
                } else {
                    OutlinedButton(
                        onClick = { onSelect(value) },
                        enabled = enabled,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    ) { Text(text, maxLines = 1) }
                }
            }
        }
    }
}

@Composable
fun ToggleRow(label: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}

/** Advanced model: editable prompt text, visible/hidden verbs, offered verbs, save/reset defaults. */
@Composable
fun AdvancedPromptPanel(
    prompts: PromptConfig,
    enabled: Boolean,
    status: String?,
    onChange: (PromptConfig) -> Unit,
    onSaveDefault: () -> Unit,
    onResetFactory: () -> Unit,
) {
    val clean = prompts.normalized()
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            "Prompt fields lock with the world. Blank text uses the built-in default. " +
                "Saved default prompt sets apply to new worlds only.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        ConfigTextField(
            label = "Seed frame text (blank = generated frame)",
            value = prompts.seedFrameOverride,
            enabled = enabled,
            singleLine = false,
            supporting = "A non-blank value replaces the generated seed frame body. {name} becomes the resident name.",
            onChange = { onChange(prompts.copy(seedFrameOverride = it)) },
        )
        ConfigTextField(
            label = "Order line (blank = default)",
            value = prompts.orderLine,
            enabled = enabled,
            supporting = "Default: \"${PromptConfig.DEFAULT_ORDER_LINE}\". Used in native frames.",
            onChange = { onChange(prompts.copy(orderLine = it)) },
        )
        ConfigTextField(
            label = "Journal question (blank = default)",
            value = prompts.journalQuestion,
            enabled = enabled,
            supporting = "Default (second/name voice): \"What happened, and what do you want to remember?\"",
            onChange = { onChange(prompts.copy(journalQuestion = it)) },
        )
        ConfigTextField(
            label = "Journal honesty line (blank = default exact line)",
            value = prompts.journalHonestyLine,
            enabled = enabled,
            supporting = "Default: \"${PromptConfig.DEFAULT_HONESTY_LINE}\". Stays exact in first-person voice.",
            onChange = { onChange(prompts.copy(journalHonestyLine = it)) },
        )
        ConfigTextField(
            label = "Trigger text (blank = default per voice)",
            value = prompts.triggerText,
            enabled = enabled,
            supporting = "Default: second/name \"You are awake.\" / \"Name, you are awake.\"; first person \"I am awake.\"",
            onChange = { onChange(prompts.copy(triggerText = it)) },
        )
        Text("Tools visible / hidden and offered verbs", style = MaterialTheme.typography.labelLarge)
        for (verb in PromptConfig.ALL_OFFERABLE) {
            val isJournalVerb = verb in PromptConfig.JOURNAL_VERB_CATALOG
            val offeredList = if (isJournalVerb) clean.offeredJournalVerbs else clean.offeredActionVerbs
            val hidden = clean.isHidden(verb)
            val offeredNow = verb in offeredList && !hidden
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Checkbox(
                    checked = offeredNow,
                    onCheckedChange = { checked ->
                        if (checked) {
                            val withOffered = if (isJournalVerb) {
                                prompts.copy(
                                    offeredJournalVerbs = (offeredList + verb).distinct(),
                                    hiddenVerbs = clean.hiddenVerbs - verb,
                                )
                            } else {
                                prompts.copy(
                                    offeredActionVerbs = (offeredList + verb).distinct(),
                                    hiddenVerbs = clean.hiddenVerbs - verb,
                                )
                            }
                            onChange(withOffered.normalized())
                        } else {
                            val remaining = offeredList.filter { it != verb }
                            if (remaining.isEmpty()) {
                                // The last offered verb in a turn kind stays offered.
                                onChange(prompts)
                            } else {
                                val hiddenList = (clean.hiddenVerbs + verb).distinct()
                                val without = if (isJournalVerb) {
                                    prompts.copy(offeredJournalVerbs = remaining, hiddenVerbs = hiddenList)
                                } else {
                                    prompts.copy(offeredActionVerbs = remaining, hiddenVerbs = hiddenList)
                                }
                                onChange(without.normalized())
                            }
                        }
                    },
                    enabled = enabled,
                )
                Text(
                    "$verb · offered=$offeredNow · visible=${!hidden}",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        Text(
            "Uncheck to hide a verb or remove it from the offered set. The last offered verb in a turn kind stays offered.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = onSaveDefault,
                enabled = enabled || true,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
            ) { Text("Save prompt set as new default", maxLines = 1) }
            OutlinedButton(
                onClick = onResetFactory,
                enabled = true,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
            ) { Text("Reset prompts to factory defaults", maxLines = 1) }
        }
        if (!status.isNullOrBlank()) {
            Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        }
    }
}

/** World parameters: names, food, weather, multipliers, pacing, and 2B-stored fields. */
@Composable
fun WorldGenerationPanel(
    worldConfig: WorldConfig,
    bodyConfig: BodyRuleConfig,
    enabled: Boolean,
    onWorldChange: (WorldConfig) -> Unit,
    onBodyChange: (BodyRuleConfig) -> Unit,
    onReset: () -> Unit,
) {
    val gen = worldConfig.generation
    fun updateGen(next: WorldGenConfig) {
        runCatching { onWorldChange(worldConfig.withGeneration(next)) }
    }
    fun updateBody(next: BodyRuleConfig) {
        runCatching { onBodyChange(next) }.onFailure { }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Thing names (blank resets a name to its default)", style = MaterialTheme.typography.labelLarge)
        for ((key, default) in ThingNames.EDITABLE_LABELS) {
            ConfigTextField(
                label = key,
                value = gen.names.label(key, default),
                enabled = enabled,
                onChange = { text ->
                    val next = if (text.isBlank()) gen.names.reset(key) else gen.names.withLabel(key, text)
                    updateGen(gen.copy(names = next))
                },
            )
        }
        for (phenomenon in Phenomenon.entries) {
            ConfigTextField(
                label = "phenomenon.${phenomenon.key}",
                value = worldConfig.phenomena.labelFor(phenomenon),
                enabled = enabled,
                onChange = { text ->
                    val next = if (text.isBlank()) worldConfig.phenomena.reset(phenomenon)
                    else worldConfig.phenomena.withLabel(phenomenon, text)
                    runCatching { onWorldChange(worldConfig.copy(phenomena = next)) }
                },
            )
        }
        Text("What is safe to eat and food values", style = MaterialTheme.typography.labelLarge)
        for (item in ItemKind.entries) {
            ToggleRow(
                label = "${gen.itemLabel(item)} (${item.id}) safe to eat",
                checked = gen.food.isEdible(item.id),
                enabled = enabled,
            ) { on ->
                runCatching { updateGen(gen.copy(food = gen.food.withEdible(item.id, on))) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ConfigNumberField(
                    label = "${item.id} hunger delta",
                    value = gen.food.hungerFor(item.id, bodyConfig),
                    enabled = enabled,
                    onChange = { value ->
                        runCatching { updateGen(gen.copy(food = gen.food.withHunger(item.id, value))) }
                    },
                )
                ConfigNumberField(
                    label = "${item.id} health delta",
                    value = gen.food.healthFor(item.id, bodyConfig),
                    enabled = enabled,
                    onChange = { value ->
                        runCatching { updateGen(gen.copy(food = gen.food.withHealth(item.id, value))) }
                    },
                )
            }
        }
        Text("Weather frequencies (weights; each block must total above zero)", style = MaterialTheme.typography.labelLarge)
        for (phenomenon in WeatherFrequencies.DAY_ORDER) {
            ConfigNumberField(
                label = "day weight · ${phenomenon.key}",
                value = gen.weatherFrequencies.dayWeight(phenomenon),
                enabled = enabled,
                onChange = { value ->
                    runCatching { updateGen(gen.copy(weatherFrequencies = gen.weatherFrequencies.withDay(phenomenon, value))) }
                },
            )
        }
        for (phenomenon in WeatherFrequencies.NIGHT_ORDER) {
            ConfigNumberField(
                label = "night weight · ${phenomenon.key}",
                value = gen.weatherFrequencies.nightWeight(phenomenon),
                enabled = enabled,
                onChange = { value ->
                    runCatching { updateGen(gen.copy(weatherFrequencies = gen.weatherFrequencies.withNight(phenomenon, value))) }
                },
            )
        }
        Text(
            "Weather totals: day ${WeatherFrequencies.DAY_ORDER.sumOf { gen.weatherFrequencies.dayWeight(it) }} | " +
                "night ${WeatherFrequencies.NIGHT_ORDER.sumOf { gen.weatherFrequencies.nightWeight(it) }}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        ChoiceRow(
            label = "Cold energy multiplier (sleep recovery penalty)",
            options = listOf("1.0" to "1x", "1.5" to "1.5x", "2.0" to "2x"),
            selected = gen.coldEnergyMultiplier.toString(),
            enabled = enabled,
        ) { selected ->
            runCatching { updateGen(gen.copy(coldEnergyMultiplier = selected.toDouble())) }
        }
        ChoiceRow(
            label = "Wet energy multiplier (sleep recovery penalty)",
            options = listOf("1.0" to "1x", "1.5" to "1.5x", "2.0" to "2x"),
            selected = gen.wetEnergyMultiplier.toString(),
            enabled = enabled,
        ) { selected ->
            runCatching { updateGen(gen.copy(wetEnergyMultiplier = selected.toDouble())) }
        }
        ChoiceRow(
            label = "Minutes per action reply",
            options = listOf("15" to "15", "30" to "30", "45" to "45", "60" to "60"),
            selected = gen.minutesPerActionReply.toString(),
            enabled = enabled,
        ) { selected -> runCatching { updateGen(gen.copy(minutesPerActionReply = selected.toInt())) } }
        ConfigNumberField(
            label = "Perception radius (tiles)",
            value = bodyConfig.sightRadius,
            enabled = enabled,
            onChange = { value -> updateBody(bodyConfig.copy(sightRadius = value.coerceIn(1, 16))) },
        )
        ConfigNumberField(
            label = "Take reach (tiles)",
            value = bodyConfig.takeReachTiles,
            enabled = enabled,
            onChange = { value -> updateBody(bodyConfig.copy(takeReachTiles = value.coerceAtLeast(0))) },
        )
        ConfigSliderRow(
            label = "Resource scarcity (stored for 2B)",
            valueText = String.format(Locale.US, "%.0f%%", gen.resourceScarcity * 100.0),
            value = (gen.resourceScarcity * 100.0).toFloat(),
            min = 0f,
            max = 100f,
            enabled = enabled,
            steps = 9,
        ) { raw -> runCatching { updateGen(gen.copy(resourceScarcity = (raw.roundToInt() / 100.0))) } }
        ConfigSliderRow(
            label = "Replenishment / regrowth rate per hour (stored for 2B)",
            valueText = String.format(Locale.US, "%.1f", gen.regrowthRate),
            value = gen.regrowthRate.toFloat(),
            min = 0f,
            max = 10f,
            enabled = enabled,
        ) { raw -> runCatching { updateGen(gen.copy(regrowthRate = ((raw * 2f).roundToInt() / 2f).toDouble())) } }
        ConfigSliderRow(
            label = "Yield per take (stored for 2B)",
            valueText = String.format(Locale.US, "%.1f", gen.yieldPerTake),
            value = gen.yieldPerTake.toFloat(),
            min = 0f,
            max = 5f,
            enabled = enabled,
        ) { raw -> runCatching { updateGen(gen.copy(yieldPerTake = ((raw * 2f).roundToInt() / 2f).toDouble())) } }
        ToggleRow(
            label = "Depletion on take (stored for 2B)",
            checked = gen.depletionEnabled,
            enabled = enabled,
        ) { on -> runCatching { updateGen(gen.copy(depletionEnabled = on)) } }
        Text(
            "Item sizes and size conditions (stored for 2B; enforced in Phase 2B)",
            style = MaterialTheme.typography.labelLarge,
        )
        for (item in ItemKind.entries) {
            ChoiceRow(
                label = "Item size · ${gen.itemLabel(item)} (${item.id})",
                options = ItemSize.entries.map { it.name to it.label },
                selected = gen.sizeOf(item.id).name,
                enabled = enabled,
            ) { selected -> runCatching { updateGen(gen.withSize(item.id, ItemSize.fromStored(selected))) } }
        }
        ConfigNumberField(
            label = "Pack capacity (size units, 2B)",
            value = gen.sizeRules.packCapacity,
            enabled = enabled,
            onChange = { value -> runCatching { updateGen(gen.copy(sizeRules = gen.sizeRules.copy(packCapacity = value))) } },
        )
        ConfigNumberField(
            label = "Carry limit (most items, 2B)",
            value = gen.sizeRules.carryLimit,
            enabled = enabled,
            onChange = { value -> runCatching { updateGen(gen.copy(sizeRules = gen.sizeRules.copy(carryLimit = value))) } },
        )
        ChoiceRow(
            label = "Not-takeable size (this size and larger, 2B)",
            options = ItemSize.entries.map { it.name to it.label },
            selected = gen.sizeRules.notTakeable.name,
            enabled = enabled,
        ) { selected ->
            runCatching { updateGen(gen.copy(sizeRules = SizeRules(gen.sizeRules.packCapacity, gen.sizeRules.carryLimit, ItemSize.fromStored(selected)))) }
        }
        Text(
            "Item sizes, pack capacity, carry limit, not-takeable, yield per take, depletion, scarcity, " +
                "and regrowth are saved with the world now. Their systems arrive in Phase 2B and are not enforced in 2A.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedButton(onClick = onReset, enabled = true) { Text("Reset world parameters to defaults") }
    }
}

/** Body parameters: names, values, rates, costs, thresholds, sensation text, recovery, toggles. */
@Composable
fun BodyParametersPanel(
    body: BodyRuleConfig,
    energyEnabled: Boolean,
    hungerEnabled: Boolean,
    enabled: Boolean,
    onBodyChange: (BodyRuleConfig) -> Unit,
    onTogglesChange: (BodyRuleToggles) -> Unit,
    onReset: () -> Unit,
) {
    fun update(next: BodyRuleConfig) {
        runCatching { onBodyChange(next) }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Stat names", style = MaterialTheme.typography.labelLarge)
        for ((key, default) in listOf("energy" to "Energy", "hunger" to "Hunger", "health" to "Health")) {
            ConfigTextField(
                label = "stat name · $key",
                value = body.statName(key, default),
                enabled = enabled,
                onChange = { text ->
                    val next = if (text.isBlank()) body.copy(statNames = body.statNames - key) else body.withStatName(key, text)
                    runCatching { onBodyChange(next) }
                },
            )
        }
        Text("Starting values and depletion", style = MaterialTheme.typography.labelLarge)
        ConfigNumberField("Start ${body.statName("energy", "Energy")}", body.startEnergy, enabled) { v -> update(body.copy(startEnergy = v.coerceIn(0, 100))) }
        ConfigNumberField("Start ${body.statName("hunger", "Hunger")}", body.startHunger, enabled) { v -> update(body.copy(startHunger = v.coerceIn(0, 100))) }
        ConfigNumberField("Start ${body.statName("health", "Health")}", body.startHealth, enabled) { v -> update(body.copy(startHealth = v.coerceIn(body.healthFloor, 100))) }
        ConfigNumberField("Energy drain per turn while awake", body.awakeEnergyDrain, enabled) { v -> update(body.copy(awakeEnergyDrain = v.coerceAtLeast(0))) }
        ConfigNumberField("Energy drain every N awake turns", body.awakeEnergyDrainEveryTurns, enabled) { v -> update(body.copy(awakeEnergyDrainEveryTurns = v.coerceAtLeast(1))) }
        ConfigNumberField("Hunger gain per turn while awake", body.hungerPerTurn, enabled) { v -> update(body.copy(hungerPerTurn = v.coerceAtLeast(0))) }
        ConfigNumberField("Hunger gain every N awake turns", body.hungerGainEveryTurns, enabled) { v -> update(body.copy(hungerGainEveryTurns = v.coerceAtLeast(1))) }
        ToggleRow("${body.statName("energy", "Energy")} on", energyEnabled, enabled) { on -> onTogglesChange(BodyRuleToggles(energyEnabled = on, hungerEnabled = hungerEnabled)) }
        ToggleRow("${body.statName("hunger", "Hunger")} on", hungerEnabled, enabled) { on -> onTogglesChange(BodyRuleToggles(energyEnabled = energyEnabled, hungerEnabled = on)) }
        Text("Effort costs per verb", style = MaterialTheme.typography.labelLarge)
        ConfigNumberField("Walk energy per tile", body.walkEnergyPerTile, enabled) { v -> update(body.copy(walkEnergyPerTile = v.coerceAtLeast(0))) }
        ConfigNumberField("Walk minimum energy", body.walkMinEnergy, enabled) { v -> update(body.copy(walkMinEnergy = v.coerceAtLeast(0))) }
        ConfigNumberField("Walk tiles per turn", body.walkTilesPerTurn, enabled) { v -> update(body.copy(walkTilesPerTurn = v.coerceAtLeast(1))) }
        ConfigNumberField("Take energy", body.takeEnergy, enabled) { v -> update(body.copy(takeEnergy = v.coerceAtLeast(0))) }
        ConfigNumberField("Eat energy", body.eatEnergy, enabled) { v -> update(body.copy(eatEnergy = v.coerceAtLeast(0))) }
        ConfigNumberField("Non-food eat energy", body.nonFoodEatEnergy, enabled) { v -> update(body.copy(nonFoodEatEnergy = v.coerceAtLeast(0))) }
        ConfigNumberField("Rain effort extra", body.rainEffortExtra, enabled) { v -> update(body.copy(rainEffortExtra = v.coerceAtLeast(0))) }
        ConfigNumberField("Do-nothing energy cost", body.doNothingEnergyCost, enabled) { v -> update(body.copy(doNothingEnergyCost = v.coerceAtLeast(0))) }
        Text("Threshold values", style = MaterialTheme.typography.labelLarge)
        ConfigNumberField("Energy tired at or below", body.energyTiredThreshold, enabled) { v -> update(body.copy(energyTiredThreshold = v)) }
        ConfigNumberField("Energy heavy at or below", body.energyHeavyThreshold, enabled) { v -> update(body.copy(energyHeavyThreshold = v)) }
        ConfigNumberField("Energy very heavy at or below", body.energyVeryHeavyThreshold, enabled) { v -> update(body.copy(energyVeryHeavyThreshold = v)) }
        ConfigNumberField("Hunger hollow at or above", body.hungerHollowThreshold, enabled) { v -> update(body.copy(hungerHollowThreshold = v)) }
        ConfigNumberField("Hunger empty at or above", body.hungerEmptyThreshold, enabled) { v -> update(body.copy(hungerEmptyThreshold = v)) }
        ConfigNumberField("Hunger aching at or above", body.hungerAchingThreshold, enabled) { v -> update(body.copy(hungerAchingThreshold = v)) }
        ConfigNumberField("Health aching at or below", body.healthAchingThreshold, enabled) { v -> update(body.copy(healthAchingThreshold = v)) }
        ConfigNumberField("Health worn at or below", body.healthWornThreshold, enabled) { v -> update(body.copy(healthWornThreshold = v)) }
        ConfigNumberField("Health sore at or below", body.healthSoreThreshold, enabled) { v -> update(body.copy(healthSoreThreshold = v)) }
        ConfigNumberField("Hunger high threshold (sleep recovery halved)", body.hungerHighThreshold, enabled) { v -> update(body.copy(hungerHighThreshold = v)) }
        Text("Exact sensation text per threshold", style = MaterialTheme.typography.labelLarge)
        for ((key, default) in BodySensations.EDITABLE_TEXTS) {
            ConfigTextField(
                label = "sensation · $key",
                value = body.sensationTexts[key]?.trim()?.takeIf { it.isNotEmpty() } ?: default,
                enabled = enabled,
                singleLine = false,
                onChange = { text ->
                    val next = if (text.isBlank()) body.copy(sensationTexts = body.sensationTexts - key)
                    else body.withSensationText(key, text)
                    runCatching { onBodyChange(next) }
                },
            )
        }
        Text("Rest, nap, long rest, and limits", style = MaterialTheme.typography.labelLarge)
        ConfigNumberField("Rest energy per turn", body.restEnergyPerTurn, enabled) { v -> update(body.copy(restEnergyPerTurn = v.coerceAtLeast(0))) }
        ConfigNumberField("Rest cap per awake period", body.restMaxEnergyPerAwakePeriod, enabled) { v -> update(body.copy(restMaxEnergyPerAwakePeriod = v.coerceAtLeast(0))) }
        ConfigNumberField("Nap turns", body.napTurns, enabled) { v -> update(body.copy(napTurns = v.coerceAtLeast(1))) }
        ConfigNumberField("Nap energy per turn", body.napEnergyPerTurn, enabled) { v -> update(body.copy(napEnergyPerTurn = v.coerceAtLeast(0))) }
        ConfigNumberField("Nap cap between long rests", body.maxNapsBetweenLongRests, enabled) { v -> update(body.copy(maxNapsBetweenLongRests = v.coerceAtLeast(0))) }
        ConfigNumberField("Long rest turns", body.longRestTurns, enabled) { v -> update(body.copy(longRestTurns = v.coerceAtLeast(1))) }
        ConfigNumberField("Long rest energy per turn", body.longRestEnergyPerTurn, enabled) { v -> update(body.copy(longRestEnergyPerTurn = v.coerceAtLeast(0))) }
        ConfigNumberField("Sleep exposed energy penalty per turn", body.sleepExposedPenaltyPerTurn, enabled) { v -> update(body.copy(sleepExposedPenaltyPerTurn = v.coerceAtLeast(0))) }
        ConfigNumberField("Sleep cold energy penalty per turn", body.sleepColdPenaltyPerTurn, enabled) { v -> update(body.copy(sleepColdPenaltyPerTurn = v.coerceAtLeast(0))) }
        ConfigNumberField("Sleep wet energy penalty per turn", body.sleepWetPenaltyPerTurn, enabled) { v -> update(body.copy(sleepWetPenaltyPerTurn = v.coerceAtLeast(0))) }
        ConfigNumberField("Exposed health loss per hour", body.sleepExposedHealthLossPerHour, enabled) { v -> update(body.copy(sleepExposedHealthLossPerHour = v.coerceAtLeast(0))) }
        ConfigNumberField("Health floor", body.healthFloor, enabled) { v -> update(body.copy(healthFloor = v.coerceIn(0, 99))) }
        ConfigNumberField("Spent threshold (nap/rest becomes long rest)", body.spentEnergyThreshold, enabled) { v -> update(body.copy(spentEnergyThreshold = v.coerceIn(1, 100))) }
        ConfigNumberField("Collapse wake energy threshold", body.collapseWakeEnergy, enabled) { v -> update(body.copy(collapseWakeEnergy = v.coerceIn(1, 100))) }
        OutlinedButton(onClick = onReset, enabled = true) { Text("Reset body parameters to defaults") }
    }
}

/** Helper so the UI can clear any app-level saved prompt default from the prompt section. */
suspend fun clearSavedPromptDefault(context: android.content.Context) {
    withContext(Dispatchers.IO) { com.gemmavillage.app.world.PromptDefaultsStore.clear(context) }
}
