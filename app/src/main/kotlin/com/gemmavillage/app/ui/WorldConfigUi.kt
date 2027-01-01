package com.gemmavillage.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.FlowRowScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.gemmavillage.core.config.BodyRuleConfig
import com.gemmavillage.core.config.BodyRuleToggles
import com.gemmavillage.core.config.ExamineTexts
import com.gemmavillage.core.config.ItemSize
import com.gemmavillage.core.config.Phenomenon
import com.gemmavillage.core.config.PromptConfig
import com.gemmavillage.core.config.PromptPreset
import com.gemmavillage.core.config.PromptPresets
import com.gemmavillage.core.config.PromptSection
import com.gemmavillage.core.config.SizeRules
import com.gemmavillage.core.config.WeatherFrequencies
import com.gemmavillage.core.config.WorldConfig
import com.gemmavillage.core.config.WorldGenConfig
import com.gemmavillage.core.config.WorldThing
import com.gemmavillage.core.config.WorldThingCard
import com.gemmavillage.core.config.WorldThingCatalog
import com.gemmavillage.core.config.thingCard
import com.gemmavillage.core.config.withThingEdible
import com.gemmavillage.core.config.withThingExamine
import com.gemmavillage.core.config.withThingHealth
import com.gemmavillage.core.config.withThingHunger
import com.gemmavillage.core.config.withThingName
import com.gemmavillage.core.config.withThingSize
import com.gemmavillage.core.world.BodySensations
import com.gemmavillage.core.world.ItemCatalog
import com.gemmavillage.core.world.ItemKind
import com.gemmavillage.core.prompt.PromptSectionDefaults
import com.gemmavillage.core.world.ResidentUpdateVoice
import com.gemmavillage.core.world.ResidentVoice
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

// ---------------------------------------------------------------------------------------------
// Compact field building blocks: each item shows its label and control with the value right
// under it. Small boxes only, never full-width text areas.
// ---------------------------------------------------------------------------------------------

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CompactFlow(content: @Composable FlowRowScope.() -> Unit) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        content = content,
    )
}

@Composable
fun CompactItem(
    modifier: Modifier = Modifier.width(156.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(2.dp),
        content = content,
    )
}

@Composable
private fun compactInputColors(enabled: Boolean): androidx.compose.ui.graphics.Color =
    if (enabled) MaterialTheme.colorScheme.onSurface
    else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)

@Composable
private fun CompactInputBox(
    enabled: Boolean,
    modifier: Modifier = Modifier.width(78.dp),
    content: @Composable () -> Unit,
) {
    val borderColor = if (enabled) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.outlineVariant
    Box(
        modifier = modifier
            .border(1.dp, borderColor, RoundedCornerShape(6.dp))
            .padding(horizontal = 8.dp, vertical = 7.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        content()
    }
}

/** Small label above a small number box. The value sits directly under its label. */
@Composable
fun CompactNumberField(
    label: String,
    value: Int,
    enabled: Boolean,
    modifier: Modifier = Modifier.width(156.dp),
    onChange: (Int) -> Unit,
) {
    var text by remember { mutableStateOf(value.toString()) }
    var focused by remember { mutableStateOf(false) }
    // Only resync while not editing, so partial keystrokes (for example "5" on the way to
    // "50") are never overwritten by a clamped value. On blur the field shows the saved value.
    LaunchedEffect(value) {
        if (!focused && text.toIntOrNull() != value) text = value.toString()
    }
    CompactItem(modifier) {
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
        CompactInputBox(enabled) {
            BasicTextField(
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
                singleLine = true,
                enabled = enabled,
                textStyle = MaterialTheme.typography.bodySmall.copy(color = compactInputColors(enabled)),
                modifier = Modifier
                    .fillMaxWidth()
                    .onFocusChanged { state ->
                        val wasFocused = focused
                        focused = state.isFocused
                        if (wasFocused && !state.isFocused && text.toIntOrNull() != value) {
                            text = value.toString()
                        }
                    },
            )
        }
    }
}

/** Small label above a small text box. */
@Composable
fun CompactTextField(
    label: String,
    value: String,
    enabled: Boolean,
    modifier: Modifier = Modifier.width(132.dp),
    singleLine: Boolean = true,
    onChange: (String) -> Unit,
) {
    CompactItem(modifier) {
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        CompactTextFieldBox(enabled, Modifier.fillMaxWidth()) {
            BasicTextField(
                value = value,
                onValueChange = onChange,
                singleLine = singleLine,
                enabled = enabled,
                textStyle = MaterialTheme.typography.bodySmall.copy(color = compactInputColors(enabled)),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun CompactTextFieldBox(
    enabled: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val borderColor = if (enabled) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.outlineVariant
    Box(
        modifier = modifier
            .border(1.dp, borderColor, RoundedCornerShape(6.dp))
            .padding(horizontal = 7.dp, vertical = 5.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        content()
    }
}

/** Compact toggle: label on the left, switch right beside it. */
@Composable
fun CompactToggle(
    label: String,
    checked: Boolean,
    enabled: Boolean,
    width: Dp = 156.dp,
    onChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.width(width),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}

@Composable
private fun CompactOptionButton(
    text: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val padding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
    if (selected) {
        Button(
            onClick = onClick,
            enabled = enabled,
            contentPadding = padding,
            modifier = Modifier.height(36.dp),
        ) { Text(text, style = MaterialTheme.typography.bodySmall, maxLines = 1) }
    } else {
        OutlinedButton(
            onClick = onClick,
            enabled = enabled,
            contentPadding = padding,
            modifier = Modifier.height(36.dp),
        ) { Text(text, style = MaterialTheme.typography.bodySmall, maxLines = 1) }
    }
}

/** Options wrap onto new lines so every choice stays visible on a narrow phone screen. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OptionButtons(
    options: List<Pair<String, String>>,
    selected: String,
    enabled: Boolean,
    onSelect: (String) -> Unit,
) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        for ((value, text) in options) {
            CompactOptionButton(text, value == selected, enabled) { onSelect(value) }
        }
    }
}

/** Compact choice: label above, small option buttons directly underneath (they wrap). */
@Composable
fun ChoiceRow(
    label: String,
    options: List<Pair<String, String>>,
    selected: String,
    enabled: Boolean,
    onSelect: (String) -> Unit,
) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OptionButtons(options, selected, enabled, onSelect)
    }
}

/** One-line item: label on the left, toggle right beside it. Used by every condition group. */
@Composable
fun CompactSwitchRow(
    label: String,
    checked: Boolean,
    enabled: Boolean,
    onChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}

/**
 * Holds the latest value across sequential edits. Used by world-slider callbacks so one slider
 * edit never reverts an edit made through another control.
 */
class SequentialEditState<T>(initial: T) {
    var value: T = initial
        private set

    fun apply(edit: (T) -> T): T {
        value = edit(value)
        return value
    }
}

/** Small slider with a always-visible track, filled portion, round thumb, and drag/tap input. */
@Composable
fun CompactSlider(
    value: Float,
    min: Float,
    max: Float,
    enabled: Boolean,
    onChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val trackColor = MaterialTheme.colorScheme.surfaceVariant
    val activeColor = if (enabled) MaterialTheme.colorScheme.primary
    else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
    val fraction = if (max > min) ((value.coerceIn(min, max) - min) / (max - min)) else 0f
    val latestOnChange by rememberUpdatedState(onChange)
    val padPx = with(LocalDensity.current) { 10.dp.toPx() }
    var widthPx by remember { mutableIntStateOf(1) }
    fun valueAt(x: Float): Float {
        val usable = (widthPx - padPx * 2f).coerceAtLeast(1f)
        val f = ((x - padPx) / usable).coerceIn(0f, 1f)
        return min + f * (max - min)
    }
    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(32.dp)
            .onSizeChanged { widthPx = it.width.coerceAtLeast(1) }
            .pointerInput(enabled, min, max, padPx, widthPx) {
                if (!enabled) return@pointerInput
                detectTapGestures { offset -> latestOnChange(valueAt(offset.x)) }
            }
            .pointerInput(enabled, min, max, padPx, widthPx) {
                if (!enabled) return@pointerInput
                detectDragGestures(onDragStart = { offset -> latestOnChange(valueAt(offset.x)) }) { change, _ ->
                    change.consume()
                    latestOnChange(valueAt(change.position.x))
                }
            },
    ) {
        val stroke = 6.dp.toPx()
        val y = size.height / 2f
        val startX = padPx
        val endX = size.width - padPx
        val thumbX = startX + (endX - startX) * fraction
        drawLine(trackColor, Offset(startX, y), Offset(endX, y), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(activeColor, Offset(startX, y), Offset(thumbX, y), strokeWidth = stroke, cap = StrokeCap.Round)
        drawCircle(activeColor, radius = 8.dp.toPx(), center = Offset(thumbX, y))
    }
}

/** Label + numeric value on one line, visible slider track directly underneath. */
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
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(label, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
            Text(valueText, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
        }
        if (min < max) {
            CompactSlider(
                value = value,
                min = min,
                max = max,
                enabled = enabled,
                onChange = onChange,
            )
        }
    }
}

@Composable
fun ToggleRow(label: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    CompactToggle(label = label, checked = checked, enabled = enabled, width = 220.dp, onChange = onChange)
}

/**
 * Prompt or sensation text field. Shows the actual current text, or the actual built-in default
 * text when no custom text is set, in full with small text. Edit opens the editor pre-filled
 * with that exact text so small changes can be made to the real default. Saving the default
 * text unchanged stores blank, so the field keeps following the built-in default.
 */
@Composable
fun PreviewEditField(
    label: String,
    value: String,
    defaultText: String,
    enabled: Boolean,
    supporting: String? = null,
    onSave: (String) -> Unit,
) {
    var editing by remember { mutableStateOf(false) }
    val isDefault = value.isBlank()
    val shown = (if (isDefault) defaultText else value).trim()
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                if (isDefault) "$label · default" else "$label · custom",
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.weight(1f),
            )
            OutlinedButton(
                onClick = { editing = true },
                enabled = enabled,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 2.dp),
                modifier = Modifier.height(34.dp),
            ) { Text("Edit", style = MaterialTheme.typography.bodySmall) }
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(6.dp))
                .padding(horizontal = 8.dp, vertical = 6.dp),
        ) {
            Text(
                shown.ifEmpty { "(empty)" },
                style = MaterialTheme.typography.bodySmall,
                color = if (isDefault) MaterialTheme.colorScheme.onSurfaceVariant
                else MaterialTheme.colorScheme.onSurface,
            )
        }
        if (!supporting.isNullOrBlank()) {
            Text(
                supporting,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    if (editing) {
        var draft by remember(value, defaultText) {
            mutableStateOf(if (value.isBlank()) defaultText.trim() else value)
        }
        AlertDialog(
            onDismissRequest = { editing = false },
            title = { Text(label) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = draft,
                        onValueChange = { draft = it },
                        singleLine = false,
                        minLines = 4,
                        enabled = enabled,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        "The editor starts with the exact current or default text. Leave it blank to follow the default again.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val draftText = draft.trim()
                        onSave(if (draftText == defaultText.trim()) "" else draft)
                        editing = false
                    },
                    enabled = enabled,
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { editing = false }) { Text("Cancel") }
            },
        )
    }
}

/** Editable section with its own include toggle. Blank text follows the built-in default. */
@Composable
private fun PromptSectionEditor(
    label: String,
    section: PromptSection,
    defaultText: String,
    enabled: Boolean,
    supporting: String?,
    onSectionChange: (PromptSection) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        CompactSwitchRow(
            label = "$label · ${if (section.included) "included" else "off"}",
            checked = section.included,
            enabled = enabled,
        ) { on -> onSectionChange(section.copy(included = on)) }
        PreviewEditField(
            label = label,
            value = section.text,
            defaultText = defaultText,
            enabled = enabled,
            supporting = supporting,
            onSave = { onSectionChange(section.copy(text = it)) },
        )
    }
}

/** Prompt builder: separate editable sections, presets, live preview, verbs, save/reset. */
@Composable
fun AdvancedPromptPanel(
    prompts: PromptConfig,
    presetId: String? = null,
    voice: ResidentUpdateVoice,
    residentName: String,
    sectionDefaults: PromptSectionDefaults,
    assembledPrompt: String,
    enabled: Boolean,
    status: String?,
    onChange: (PromptConfig) -> Unit,
    onApplyPreset: (PromptPreset) -> Unit,
    onSaveDefault: () -> Unit,
    onResetFactory: () -> Unit,
) {
    val clean = prompts.normalized()
    val sections = clean.sections
    fun updateSection(build: (com.gemmavillage.core.config.PromptSectionSettings) -> com.gemmavillage.core.config.PromptSectionSettings) {
        onChange(clean.copy(sections = build(clean.sections)).normalized())
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            "Prompt sections are the sole source for the assembled prompt and are saved with the world. " +
                "Blank section text follows the built-in default; toggling a section off removes it from both preview and runtime. " +
                "Saved default prompt sets apply to new worlds only.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text("Presets", style = MaterialTheme.typography.labelLarge)
        val currentPresetLabel = PromptPresets.ALL.firstOrNull { it.id == presetId }?.label
            ?: presetId?.takeIf { it.isNotBlank() }
            ?: "not set"
        Text("Current prompt preset: $currentPresetLabel", style = MaterialTheme.typography.labelMedium)
        CompactFlow {
            for (preset in PromptPresets.ALL) {
                if (preset.id == presetId) {
                    Button(
                        onClick = { onApplyPreset(preset) },
                        enabled = enabled,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    ) { Text("${preset.label} (selected)", style = MaterialTheme.typography.bodySmall) }
                } else {
                    OutlinedButton(
                        onClick = { onApplyPreset(preset) },
                        enabled = enabled,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    ) { Text(preset.label, style = MaterialTheme.typography.bodySmall) }
                }
            }
        }
        Text(
            PromptPresets.ALL.joinToString("\n") { "${it.label}: ${it.description}" },
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text("Prompt sections (in assembly order)", style = MaterialTheme.typography.labelLarge)
        val nameLabel = if (residentName.isBlank()) {
            "Name · blank (no name line)"
        } else {
            "Name · from resident menu: $residentName"
        }
        PromptSectionEditor(
            label = nameLabel,
            section = sections.name,
            defaultText = sectionDefaults.name,
            enabled = enabled,
            supporting = "Shown first when a resident name is set. Blank name omits the name line. {name} inserts that name.",
        ) { next -> updateSection { it.copy(name = next) } }
        PromptSectionEditor(
            label = "World rules",
            section = sections.worldRules,
            defaultText = sectionDefaults.worldRules,
            enabled = enabled,
            supporting = "The How things work header plus time, free information, rain effort, and repeat verbs.",
        ) { next -> updateSection { it.copy(worldRules = next) } }
        PromptSectionEditor(
            label = "Energy explanation",
            section = sections.energy,
            defaultText = sectionDefaults.energy,
            enabled = enabled,
            supporting = "How effort, rest, sleep, and zero energy work here.",
        ) { next -> updateSection { it.copy(energy = next) } }
        PromptSectionEditor(
            label = "Hunger explanation",
            section = sections.hunger,
            defaultText = sectionDefaults.hunger,
            enabled = enabled,
            supporting = "How hunger changes and how food eases it.",
        ) { next -> updateSection { it.copy(hunger = next) } }
        PromptSectionEditor(
            label = "Journal prompt",
            section = sections.journalPrompt,
            defaultText = sectionDefaults.journalPrompt,
            enabled = enabled,
            supporting = "Journal honesty, the journal header, and the plain-text journal prompt. This section is the compression prompt and the seed journal line.",
        ) { next -> updateSection { it.copy(journalPrompt = next) } }
        PromptSectionEditor(
            label = "Autonomy / no-user line · default off",
            section = sections.autonomy,
            defaultText = sectionDefaults.autonomy,
            enabled = enabled,
            supporting = "Off by default. Turn it on if you want the autonomy line in the prompt.",
        ) { next -> updateSection { it.copy(autonomy = next) } }
        Text("Live preview (exact runtime assembled seed prompt)", style = MaterialTheme.typography.labelLarge)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(6.dp))
                .padding(horizontal = 8.dp, vertical = 6.dp),
        ) {
            Text(
                assembledPrompt.ifEmpty { "(empty)" },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        Text("Tools visible / hidden and offered action verbs", style = MaterialTheme.typography.labelLarge)
        for (verb in PromptConfig.ALL_OFFERABLE) {
            val offeredList = clean.offeredActionVerbs
            val hidden = clean.isHidden(verb)
            val offeredNow = verb in offeredList && !hidden
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Checkbox(
                    checked = offeredNow,
                    onCheckedChange = { checked ->
                        if (checked) {
                            onChange(
                                prompts.copy(
                                    offeredActionVerbs = (offeredList + verb).distinct(),
                                    hiddenVerbs = clean.hiddenVerbs - verb,
                                ).normalized(),
                            )
                        } else {
                            val remaining = offeredList.filter { it != verb }
                            if (remaining.isEmpty()) {
                                onChange(prompts)
                            } else {
                                onChange(
                                    prompts.copy(
                                        offeredActionVerbs = remaining,
                                        hiddenVerbs = (clean.hiddenVerbs + verb).distinct(),
                                    ).normalized(),
                                )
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
            "write_journal is toggleable like other action verbs. Journal turns are plain text, offer no tools, and use the journal prompt section.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            OutlinedButton(
                onClick = onSaveDefault,
                enabled = enabled,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            ) { Text("Save as my defaults", style = MaterialTheme.typography.bodySmall) }
            OutlinedButton(
                onClick = onResetFactory,
                enabled = true,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            ) { Text("Reset prompts to factory defaults", style = MaterialTheme.typography.bodySmall) }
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
    thingDefaultsStatus: String?,
    onWorldChange: (WorldConfig) -> Unit,
    onBodyChange: (BodyRuleConfig) -> Unit,
    onSaveThingDefaults: () -> Unit,
    onResetThingDefaults: () -> Unit,
    onFactoryResetThingDefaults: () -> Unit,
    onReset: () -> Unit,
) {
    val gen = worldConfig.generation
    // Build the next config inside runCatching so an invalid intermediate edit can never crash
    // the screen; the text field keeps the typed value and resyncs on blur.
    fun updateGen(build: () -> WorldGenConfig) {
        runCatching { onWorldChange(worldConfig.withGeneration(build())) }
    }
    fun updateBody(build: () -> BodyRuleConfig) {
        runCatching { onBodyChange(build()) }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Things (one card per thing; blank name or examine resets to default)", style = MaterialTheme.typography.labelLarge)
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            for (thing in WorldThingCatalog.ALL) {
                ThingCardView(
                    thing = thing,
                    config = worldConfig,
                    bodyConfig = bodyConfig,
                    enabled = enabled,
                    onWorldChange = onWorldChange,
                )
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            OutlinedButton(
                onClick = onSaveThingDefaults,
                enabled = enabled,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            ) { Text("Save as my defaults", style = MaterialTheme.typography.bodySmall) }
            OutlinedButton(
                onClick = onResetThingDefaults,
                enabled = enabled,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            ) { Text("Reset to my defaults", style = MaterialTheme.typography.bodySmall) }
            OutlinedButton(
                onClick = onFactoryResetThingDefaults,
                enabled = true,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            ) { Text("Factory reset thing cards", style = MaterialTheme.typography.bodySmall) }
        }
        Text(
            "Saved thing defaults apply to new worlds only. Reset restores your saved defaults; " +
                "factory reset clears them and restores the built-in thing catalog.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (!thingDefaultsStatus.isNullOrBlank()) {
            Text(thingDefaultsStatus, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        }
        Text("Weather frequencies: day weights (each block must total above zero)", style = MaterialTheme.typography.labelLarge)
        CompactFlow {
            for (phenomenon in WeatherFrequencies.DAY_ORDER) {
                CompactNumberField(
                    label = phenomenon.key,
                    value = gen.weatherFrequencies.dayWeight(phenomenon),
                    enabled = enabled,
                    onChange = { value ->
                        updateGen { gen.copy(weatherFrequencies = gen.weatherFrequencies.withDay(phenomenon, value.coerceAtLeast(0))) }
                    },
                )
            }
        }
        Text("Weather frequencies: night weights", style = MaterialTheme.typography.labelLarge)
        CompactFlow {
            for (phenomenon in WeatherFrequencies.NIGHT_ORDER) {
                CompactNumberField(
                    label = phenomenon.key,
                    value = gen.weatherFrequencies.nightWeight(phenomenon),
                    enabled = enabled,
                    onChange = { value ->
                        updateGen { gen.copy(weatherFrequencies = gen.weatherFrequencies.withNight(phenomenon, value.coerceAtLeast(0))) }
                    },
                )
            }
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
            updateGen { gen.copy(coldEnergyMultiplier = selected.toDouble()) }
        }
        ChoiceRow(
            label = "Wet energy multiplier (sleep recovery penalty)",
            options = listOf("1.0" to "1x", "1.5" to "1.5x", "2.0" to "2x"),
            selected = gen.wetEnergyMultiplier.toString(),
            enabled = enabled,
        ) { selected ->
            updateGen { gen.copy(wetEnergyMultiplier = selected.toDouble()) }
        }
        ChoiceRow(
            label = "Minutes per action reply",
            options = listOf("15" to "15", "30" to "30", "45" to "45", "60" to "60"),
            selected = gen.minutesPerActionReply.toString(),
            enabled = enabled,
        ) { selected -> updateGen { gen.copy(minutesPerActionReply = selected.toInt()) } }
        CompactFlow {
            CompactNumberField(
                label = "Perception radius (tiles)",
                value = bodyConfig.sightRadius,
                enabled = enabled,
                onChange = { value -> updateBody { bodyConfig.copy(sightRadius = value.coerceIn(1, 16)) } },
            )
            CompactNumberField(
                label = "Vantage sight radius (tiles)",
                value = bodyConfig.vantageSightRadius,
                enabled = enabled,
                onChange = { value -> updateBody { bodyConfig.copy(vantageSightRadius = value.coerceIn(1, 64)) } },
            )
            CompactNumberField(
                label = "Take reach (tiles)",
                value = bodyConfig.takeReachTiles,
                enabled = enabled,
                onChange = { value -> updateBody { bodyConfig.copy(takeReachTiles = value.coerceIn(0, 16)) } },
            )
        }
        CompactSwitchRow(
            label = "Depletion on take",
            checked = gen.depletionEnabled,
            enabled = enabled,
        ) { on -> updateGen { gen.copy(depletionEnabled = on) } }
        ConfigSliderRow(
            label = "Resource scarcity",
            valueText = String.format(Locale.US, "%.0f%%", gen.resourceScarcity * 100.0),
            value = (gen.resourceScarcity * 100.0).toFloat(),
            min = 0f,
            max = 100f,
            enabled = enabled,
            steps = 9,
        ) { raw -> updateGen { gen.copy(resourceScarcity = (raw.roundToInt() / 100.0)) } }
        ConfigSliderRow(
            label = "Replenishment / regrowth rate per hour",
            valueText = String.format(Locale.US, "%.1f", gen.regrowthRate),
            value = gen.regrowthRate.toFloat(),
            min = 0f,
            max = 10f,
            enabled = enabled,
        ) { raw -> updateGen { gen.copy(regrowthRate = ((raw * 2f).roundToInt() / 2f).toDouble()) } }
        ConfigSliderRow(
            label = "Yield per take",
            valueText = String.format(Locale.US, "%.1f", gen.yieldPerTake),
            value = gen.yieldPerTake.toFloat(),
            min = 0f,
            max = 10f,
            enabled = enabled,
        ) { raw -> updateGen { gen.copy(yieldPerTake = ((raw * 2f).roundToInt() / 2f).toDouble()) } }
        Text(
            "Size conditions (enforced in Phase 2B)",
            style = MaterialTheme.typography.labelLarge,
        )
        ChoiceRow(
            label = "Not-takeable size (this size and larger, 2B)",
            options = ItemSize.entries.map { it.name to it.label },
            selected = gen.sizeRules.notTakeable.name,
            enabled = enabled,
        ) { selected ->
            updateGen { gen.copy(sizeRules = SizeRules(gen.sizeRules.packCapacity, gen.sizeRules.carryLimit, ItemSize.fromStored(selected))) }
        }
        CompactFlow {
            CompactNumberField(
                label = "Pack capacity (size units, 2B)",
                value = gen.sizeRules.packCapacity,
                enabled = enabled,
                onChange = { value -> updateGen { gen.copy(sizeRules = gen.sizeRules.copy(packCapacity = value.coerceAtLeast(0))) } },
            )
            CompactNumberField(
                label = "Carry limit (most items, 2B)",
                value = gen.sizeRules.carryLimit,
                enabled = enabled,
                onChange = { value -> updateGen { gen.copy(sizeRules = gen.sizeRules.copy(carryLimit = value.coerceAtLeast(0))) } },
            )
        }
        Text(
            "Seasons & animals (Phase 2C)",
            style = MaterialTheme.typography.labelLarge,
        )
        ChoiceRow(
            label = "Starting season",
            options = com.gemmavillage.core.world.Season.entries.map { it.name to it.label },
            selected = gen.seasons.startingSeason.name,
            enabled = enabled,
        ) { selected ->
            updateGen { gen.copy(seasons = gen.seasons.copy(startingSeason = com.gemmavillage.core.world.Season.fromStored(selected))) }
        }
        CompactFlow {
            CompactNumberField(
                label = "Days per season",
                value = gen.seasons.daysPerSeason,
                enabled = enabled,
                onChange = { value -> updateGen { gen.copy(seasons = gen.seasons.copy(daysPerSeason = value.coerceIn(1, 365))) } },
            )
            CompactNumberField(
                label = "Insect sting %",
                value = (gen.animals.insectStingChance * 100.0).roundToInt(),
                enabled = enabled,
                onChange = { value -> updateGen { gen.copy(animals = gen.animals.copy(insectStingChance = (value.coerceIn(0, 100) / 100.0))) } },
            )
        }
        ConfigSliderRow(
            label = "Animal scarcity",
            valueText = String.format(Locale.US, "%.0f%%", gen.animals.scarcity * 100.0),
            value = (gen.animals.scarcity * 100.0).toFloat(),
            min = 0f,
            max = 100f,
            enabled = enabled,
            steps = 9,
        ) { raw -> updateGen { gen.copy(animals = gen.animals.copy(scarcity = (raw.roundToInt() / 100.0))) } }
        Text(
            "Thing names, sizes, food values, examine descriptions, pack capacity, carry limit, not-takeable, " +
                "yield per take, depletion, scarcity, regrowth, seasons, and animals are saved with the world and locked at creation.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedButton(onClick = onReset, enabled = true) { Text("Reset other world parameters to defaults", style = MaterialTheme.typography.bodySmall) }
    }
}

/** One world-builder card: one header row, then deltas when edible and the examine row. */
@Composable
private fun ThingCardView(
    thing: WorldThing,
    config: WorldConfig,
    bodyConfig: BodyRuleConfig,
    enabled: Boolean,
    onWorldChange: (WorldConfig) -> Unit,
) {
    val card = config.thingCard(thing, bodyConfig)
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                ThingNameField(thing, card, enabled, Modifier.weight(1f)) { text ->
                    runCatching { onWorldChange(config.withThingName(thing, text)) }
                }
                if (card.itemId != null) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        for (size in ItemSize.entries) {
                            ThingSizeChip(
                                text = size.label,
                                selected = card.size == size,
                                enabled = enabled,
                            ) { runCatching { onWorldChange(config.withThingSize(thing, size)) } }
                        }
                    }
                    CompactToggle(
                        label = "edible",
                        checked = card.edible,
                        enabled = enabled,
                        width = 80.dp,
                    ) { on -> runCatching { onWorldChange(config.withThingEdible(thing, on)) } }
                }
            }
            if (card.itemId != null && card.edible) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CompactNumberField(
                        label = "hunger delta",
                        value = card.hungerDelta ?: 0,
                        enabled = enabled,
                        modifier = Modifier.width(100.dp),
                        onChange = { value -> runCatching { onWorldChange(config.withThingHunger(thing, value)) } },
                    )
                    CompactNumberField(
                        label = "health delta",
                        value = card.healthDelta ?: 0,
                        enabled = enabled,
                        modifier = Modifier.width(100.dp),
                        onChange = { value -> runCatching { onWorldChange(config.withThingHealth(thing, value)) } },
                    )
                }
            }
            ThingExamineRow(card, enabled) { text ->
                runCatching { onWorldChange(config.withThingExamine(thing, text)) }
            }
        }
    }
}

/** Plain inline name in the card header. Blank text resets to the default on blur. */
@Composable
private fun ThingNameField(
    thing: WorldThing,
    card: WorldThingCard,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onNameChange: (String) -> Unit,
) {
    if (thing.nameKeys.isEmpty() && thing.phenomenon == null) {
        Text(
            card.name,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = modifier,
        )
        return
    }
    var draft by remember(thing.id) { mutableStateOf(card.name) }
    var focused by remember { mutableStateOf(false) }
    LaunchedEffect(card.name) {
        if (!focused && draft != card.name) draft = card.name
    }
    BasicTextField(
        value = draft,
        onValueChange = { raw ->
            draft = raw
            if (raw.isNotBlank()) onNameChange(raw)
        },
        singleLine = true,
        enabled = enabled,
        textStyle = MaterialTheme.typography.bodyMedium.copy(
            fontWeight = FontWeight.SemiBold,
            color = compactInputColors(enabled),
        ),
        modifier = modifier.onFocusChanged { state ->
            val wasFocused = focused
            focused = state.isFocused
            if (wasFocused && !state.isFocused) {
                onNameChange(if (draft.isBlank()) "" else draft)
            }
        },
    )
}

/** Small rounded size chip for the card header row. */
@Composable
private fun ThingSizeChip(
    text: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(50)
    val activeColor = MaterialTheme.colorScheme.primary
    val outlineColor = if (enabled) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.outlineVariant
    Box(
        modifier = Modifier
            .height(26.dp)
            .clip(shape)
            .background(if (selected) activeColor else Color.Transparent)
            .border(1.dp, if (selected) activeColor else outlineColor, shape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 5.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelSmall,
            color = if (selected) MaterialTheme.colorScheme.onPrimary else compactInputColors(enabled),
            maxLines = 1,
        )
    }
}

/** Examine description with a small Edit bubble beside it. Blank text resets the default. */
@Composable
private fun ThingExamineRow(card: WorldThingCard, enabled: Boolean, onSave: (String) -> Unit) {
    var editing by remember(card.thing.id) { mutableStateOf(false) }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            modifier = Modifier
                .weight(1f)
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(6.dp))
                .padding(horizontal = 8.dp, vertical = 6.dp),
        ) {
            Text(
                card.examine.ifEmpty { "(empty)" },
                style = MaterialTheme.typography.bodySmall,
                color = if (card.examineIsDefault) MaterialTheme.colorScheme.onSurfaceVariant
                else MaterialTheme.colorScheme.onSurface,
            )
        }
        OutlinedButton(
            onClick = { editing = true },
            enabled = enabled,
            shape = RoundedCornerShape(50),
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
            modifier = Modifier.height(28.dp),
        ) { Text("Edit", style = MaterialTheme.typography.labelSmall) }
    }
    if (editing) {
        var draft by remember(card.thing.id, card.examine) { mutableStateOf(card.examine) }
        AlertDialog(
            onDismissRequest = { editing = false },
            title = { Text(card.name) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = draft,
                        onValueChange = { draft = it },
                        singleLine = false,
                        minLines = 3,
                        enabled = enabled,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        "Leave blank to reset to the default: ${card.examineDefault}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onSave(draft)
                        editing = false
                    },
                    enabled = enabled,
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { editing = false }) { Text("Cancel") }
            },
        )
    }
}

/** Body parameters: names, values, rates, costs, thresholds, sensation text, recovery, toggles. */
@Composable
fun BodyParametersPanel(
    body: BodyRuleConfig,
    energyEnabled: Boolean,
    hungerEnabled: Boolean,
    enabled: Boolean,
    defaultsStatus: String?,
    showSharedToggles: Boolean = true,
    onBodyChange: (BodyRuleConfig) -> Unit,
    onTogglesChange: (BodyRuleToggles) -> Unit,
    onSaveDefaults: () -> Unit,
    onResetDefaults: () -> Unit,
    onReset: () -> Unit,
) {
    fun update(next: BodyRuleConfig) {
        runCatching { onBodyChange(next) }
    }
    fun update(build: () -> BodyRuleConfig) {
        runCatching { onBodyChange(build()) }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            "These body parameters apply to one resident only. Energy and Hunger on/off switches below are shared by all residents.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text("Stat names", style = MaterialTheme.typography.labelLarge)
        CompactFlow {
            for ((key, default) in listOf("energy" to "Energy", "hunger" to "Hunger", "health" to "Health")) {
                CompactTextField(
                    label = "stat name · $key",
                    value = body.statName(key, default),
                    enabled = enabled,
                    modifier = Modifier.width(130.dp),
                    onChange = { text ->
                        runCatching {
                            val next = if (text.isBlank()) body.copy(statNames = body.statNames - key) else body.withStatName(key, text)
                            onBodyChange(next)
                        }
                    },
                )
            }
        }
        Text("Starting values and depletion", style = MaterialTheme.typography.labelLarge)
        CompactFlow {
            CompactNumberField("Start ${body.statName("energy", "Energy")}", body.startEnergy, enabled) { v -> update(body.copy(startEnergy = v.coerceIn(0, 100))) }
            CompactNumberField("Start ${body.statName("hunger", "Hunger")}", body.startHunger, enabled) { v -> update(body.copy(startHunger = v.coerceIn(0, 100))) }
            CompactNumberField("Start ${body.statName("health", "Health")}", body.startHealth, enabled) { v -> update(body.copy(startHealth = v.coerceIn(body.healthFloor, 100))) }
            CompactNumberField("Energy drain per turn while awake", body.awakeEnergyDrain, enabled) { v -> update(body.copy(awakeEnergyDrain = v.coerceAtLeast(0))) }
            CompactNumberField("Energy drain every N awake turns", body.awakeEnergyDrainEveryTurns, enabled) { v -> update(body.copy(awakeEnergyDrainEveryTurns = v.coerceAtLeast(1))) }
            CompactNumberField("Hunger gain per turn while awake", body.hungerPerTurn, enabled) { v -> update(body.copy(hungerPerTurn = v.coerceAtLeast(0))) }
            CompactNumberField("Hunger gain every N awake turns", body.hungerGainEveryTurns, enabled) { v -> update(body.copy(hungerGainEveryTurns = v.coerceAtLeast(1))) }
        }
        if (showSharedToggles) {
            CompactSwitchRow(
                label = "${body.statName("energy", "Energy")} on",
                checked = energyEnabled,
                enabled = enabled,
            ) { on -> onTogglesChange(BodyRuleToggles(energyEnabled = on, hungerEnabled = hungerEnabled)) }
            CompactSwitchRow(
                label = "${body.statName("hunger", "Hunger")} on",
                checked = hungerEnabled,
                enabled = enabled,
            ) { on -> onTogglesChange(BodyRuleToggles(energyEnabled = energyEnabled, hungerEnabled = on)) }
        } else {
            Text(
                "Shared world switches (${body.statName("energy", "Energy")} and ${body.statName("hunger", "Hunger")}): " +
                    "${if (energyEnabled) "on" else "off"} / ${if (hungerEnabled) "on" else "off"}. Set once at world creation.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text("Effort costs per verb", style = MaterialTheme.typography.labelLarge)
        CompactFlow {
            CompactNumberField("Walk tiles per 1 energy", body.walkTilesPerEnergyUnit, enabled) { v -> update(body.copy(walkTilesPerEnergyUnit = v.coerceAtLeast(1))) }
            CompactNumberField("Walk minimum energy", body.walkMinEnergy, enabled) { v -> update(body.copy(walkMinEnergy = v.coerceIn(1, 100))) }
            CompactNumberField("Walk maximum energy", body.walkMaxEnergy, enabled) { v -> update(body.copy(walkMaxEnergy = v.coerceIn(body.walkMinEnergy, 100))) }
            CompactNumberField("Take energy", body.takeEnergy, enabled) { v -> update(body.copy(takeEnergy = v.coerceAtLeast(0))) }
            CompactNumberField("Eat energy", body.eatEnergy, enabled) { v -> update(body.copy(eatEnergy = v.coerceAtLeast(0))) }
            CompactNumberField("Non-food eat energy", body.nonFoodEatEnergy, enabled) { v -> update(body.copy(nonFoodEatEnergy = v.coerceAtLeast(0))) }
            CompactNumberField("Rain effort extra", body.rainEffortExtra, enabled) { v -> update(body.copy(rainEffortExtra = v.coerceAtLeast(0))) }
            CompactNumberField("Do-nothing energy cost", body.doNothingEnergyCost, enabled) { v -> update(body.copy(doNothingEnergyCost = v.coerceAtLeast(0))) }
        }
        Text("Threshold values", style = MaterialTheme.typography.labelLarge)
        CompactFlow {
            CompactNumberField("${body.statName("energy", "Energy")} tired at or below", body.energyTiredThreshold, enabled) { v -> update { body.withEnergyTiredThreshold(v) } }
            CompactNumberField("${body.statName("energy", "Energy")} heavy at or below", body.energyHeavyThreshold, enabled) { v -> update { body.withEnergyHeavyThreshold(v) } }
            CompactNumberField("${body.statName("energy", "Energy")} very heavy at or below", body.energyVeryHeavyThreshold, enabled) { v -> update { body.withEnergyVeryHeavyThreshold(v) } }
            CompactNumberField("Hunger hollow at or above", body.hungerHollowThreshold, enabled) { v -> update { body.withHungerHollowThreshold(v) } }
            CompactNumberField("Hunger empty at or above", body.hungerEmptyThreshold, enabled) { v -> update { body.withHungerEmptyThreshold(v) } }
            CompactNumberField("Hunger aching at or above", body.hungerAchingThreshold, enabled) { v -> update { body.withHungerAchingThreshold(v) } }
            CompactNumberField("Health aching at or below", body.healthAchingThreshold, enabled) { v -> update { body.withHealthAchingThreshold(v) } }
            CompactNumberField("Health worn at or below", body.healthWornThreshold, enabled) { v -> update { body.withHealthWornThreshold(v) } }
            CompactNumberField("Health sore at or below", body.healthSoreThreshold, enabled) { v -> update { body.withHealthSoreThreshold(v) } }
            CompactNumberField("Hunger high threshold (sleep recovery halved)", body.hungerHighThreshold, enabled) { v -> update { body.withHungerHighThreshold(v) } }
        }
        Text("Exact sensation text per threshold", style = MaterialTheme.typography.labelLarge)
        for ((key, default) in BodySensations.EDITABLE_TEXTS) {
            PreviewEditField(
                label = "sensation · $key",
                value = body.sensationTexts[key]?.trim()?.takeIf { it.isNotEmpty() } ?: "",
                defaultText = default,
                enabled = enabled,
                onSave = { text ->
                    val next = if (text.isBlank()) body.copy(sensationTexts = body.sensationTexts - key)
                    else body.withSensationText(key, text)
                    runCatching { onBodyChange(next) }
                },
            )
        }
        Text("Exact refusal text", style = MaterialTheme.typography.labelLarge)
        for ((key, default) in BodySensations.EDITABLE_REFUSAL_TEXTS) {
            PreviewEditField(
                label = "refusal · $key",
                value = body.sensationTexts[key]?.trim()?.takeIf { it.isNotEmpty() } ?: "",
                defaultText = default,
                enabled = enabled,
                onSave = { text ->
                    val next = if (text.isBlank()) body.copy(sensationTexts = body.sensationTexts - key)
                    else body.withSensationText(key, text)
                    runCatching { onBodyChange(next) }
                },
            )
        }
        Text("Rest, sleep, long rest, and limits", style = MaterialTheme.typography.labelLarge)
        CompactFlow {
            CompactNumberField("Rest energy per turn", body.restEnergyPerTurn, enabled) { v -> update(body.copy(restEnergyPerTurn = v.coerceAtLeast(0))) }
            CompactNumberField("Rest cap per awake period", body.restMaxEnergyPerAwakePeriod, enabled) { v -> update(body.copy(restMaxEnergyPerAwakePeriod = v.coerceAtLeast(0))) }
            CompactNumberField(
                "Rest/sleep refused above ${body.statName("energy", "Energy")}",
                body.restRefusalAboveEnergy,
                enabled,
            ) { v -> update { body.withRestRefusalAboveEnergy(v) } }
            CompactNumberField("Long rest turns", body.longRestTurns, enabled) { v -> update(body.copy(longRestTurns = v.coerceAtLeast(1))) }
            CompactNumberField("Long rest energy per turn", body.longRestEnergyPerTurn, enabled) { v -> update(body.copy(longRestEnergyPerTurn = v.coerceAtLeast(0))) }
            CompactNumberField("Sleep exposed energy penalty per turn", body.sleepExposedPenaltyPerTurn, enabled) { v -> update(body.copy(sleepExposedPenaltyPerTurn = v.coerceAtLeast(0))) }
            CompactNumberField("Sleep cold energy penalty per turn", body.sleepColdPenaltyPerTurn, enabled) { v -> update(body.copy(sleepColdPenaltyPerTurn = v.coerceAtLeast(0))) }
            CompactNumberField("Sleep wet energy penalty per turn", body.sleepWetPenaltyPerTurn, enabled) { v -> update(body.copy(sleepWetPenaltyPerTurn = v.coerceAtLeast(0))) }
            CompactNumberField("Exposed health loss per hour", body.sleepExposedHealthLossPerHour, enabled) { v -> update(body.copy(sleepExposedHealthLossPerHour = v.coerceAtLeast(0))) }
            CompactNumberField("Health floor", body.healthFloor, enabled) { v -> update(body.copy(healthFloor = v.coerceIn(0, 99))) }
            CompactNumberField("Spent threshold (rest becomes long rest)", body.spentEnergyThreshold, enabled) { v -> update { body.withSpentEnergyThreshold(v) } }
            CompactNumberField("Collapse wake energy threshold", body.collapseWakeEnergy, enabled) { v -> update { body.withCollapseWakeEnergy(v) } }
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            OutlinedButton(
                onClick = onSaveDefaults,
                enabled = enabled,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            ) { Text("Save as my defaults", style = MaterialTheme.typography.bodySmall) }
            OutlinedButton(
                onClick = onResetDefaults,
                enabled = enabled,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            ) { Text("Reset to my defaults", style = MaterialTheme.typography.bodySmall) }
            OutlinedButton(
                onClick = onReset,
                enabled = true,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            ) { Text("Reset body parameters to factory defaults", style = MaterialTheme.typography.bodySmall) }
        }
        Text(
            "Saved body defaults apply to new worlds only. Reset restores your saved defaults; " +
                "factory reset clears them and restores the built-in body parameters and texts.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (!defaultsStatus.isNullOrBlank()) {
            Text(defaultsStatus, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        }
    }
}

/** Helper so the UI can clear any app-level saved prompt default from the prompt section. */
suspend fun clearSavedPromptDefault(context: android.content.Context) {
    withContext(Dispatchers.IO) { com.gemmavillage.app.world.PromptDefaultsStore.clear(context) }
}
