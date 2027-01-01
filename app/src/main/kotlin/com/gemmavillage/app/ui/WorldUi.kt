package com.gemmavillage.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.gemmavillage.app.AppContainer
import com.gemmavillage.app.shelf.EntryStatus
import com.gemmavillage.app.world.BodyDefaultsStore
import com.gemmavillage.app.world.PromptDefaultsStore
import com.gemmavillage.app.world.RunLogShare
import com.gemmavillage.app.world.ThingDefaultsStore
import com.gemmavillage.app.world.TurnRecord
import com.gemmavillage.app.world.WorldCoordinator
import com.gemmavillage.app.world.WorldUiState
import com.gemmavillage.core.config.BodyRuleConfig
import com.gemmavillage.core.config.PromptConfig
import com.gemmavillage.core.config.PromptPreset
import com.gemmavillage.core.config.PromptPresets
import com.gemmavillage.core.config.WorldConfig
import com.gemmavillage.core.config.WorldGenConfig
import com.gemmavillage.core.config.WorldThingDefaults
import com.gemmavillage.core.config.thingDefaults
import com.gemmavillage.core.config.withThingDefaults
import com.gemmavillage.core.model.BackendKind
import com.gemmavillage.core.model.ModelCatalog
import com.gemmavillage.core.model.ModelEntry
import com.gemmavillage.core.model.ModelRunSettings
import com.gemmavillage.core.prompt.PromptSectionDefaults
import com.gemmavillage.core.prompt.ResidentPrompts
import com.gemmavillage.core.turn.RoundCardText
import com.gemmavillage.core.turn.TurnPolicy
import com.gemmavillage.core.world.InterventionKind
import com.gemmavillage.core.world.InterventionRecord
import com.gemmavillage.core.world.JournalEntry
import com.gemmavillage.core.world.PlacedKind
import com.gemmavillage.core.world.ResidentActionFormat
import com.gemmavillage.core.world.ResidentUpdateVoice
import com.gemmavillage.core.world.ResidentVoice
import com.gemmavillage.core.world.WORLD_SIZE
import com.gemmavillage.core.world.WorldClock
import com.gemmavillage.core.world.WorldGenerator
import com.gemmavillage.core.world.WorldKind
import com.gemmavillage.core.world.WorldRecord
import com.gemmavillage.core.world.WorldRules
import com.gemmavillage.core.world.WorldWeather
import com.gemmavillage.core.world.WorldState
import com.gemmavillage.core.world.terrainLabel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

private data class PromptPreviewData(
    val residentName: String,
    val sectionDefaults: PromptSectionDefaults,
    val assembledPrompt: String,
)

// ---------------------------------------------------------------------------------------------
// Watch screen
// ---------------------------------------------------------------------------------------------

@Composable
fun WorldScreen(
    container: AppContainer,
    coordinator: WorldCoordinator,
) {
    val ui by coordinator.ui.collectAsState()
    val shelfState by container.shelf.state.collectAsState()
    val installedModels = shelfState.entries
        .filter { it.status == EntryStatus.INSTALLED }
        .map { it.entry }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item { WorldSetupCard(coordinator, ui, installedModels) }
        ui.error?.let { message -> item { MessageCard(message, isError = true) } }
        ui.notice?.let { message -> item { MessageCard(message, isError = false) } }
        val rec = ui.record
        if (rec != null) {
            item { WatchSummaryCard(rec, ui) }
            item { WorldMapCard(rec.state) }
            item {
                SectionCard(
                    "Public log",
                    rec.state.events.reversed().take(80).map { "${WorldClock.clockLabel(it.slot)} · ${it.text}" },
                )
            }
        }
    }
}

@Composable
private fun WorldSetupCard(
    coordinator: WorldCoordinator,
    ui: WorldUiState,
    installed: List<ModelEntry>,
) {
    var seedText by rememberSaveable { mutableStateOf("1") }
    var selectedModelId by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(installed) {
        if (installed.none { it.id == selectedModelId }) {
            // Never preselect a model when several are installed. Auto-pick only the single option.
            selectedModelId = if (installed.size == 1) installed.first().id else ""
        }
    }
    val selected = installed.firstOrNull { it.id == selectedModelId }

    var backendName by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(selected?.id) {
        val entry = selected ?: return@LaunchedEffect
        val preferred = entry.backends.firstOrNull { it == BackendKind.GPU } ?: entry.backends.first()
        if (entry.backends.none { it.name == backendName }) backendName = preferred.name
    }
    val backend = selected?.backends?.firstOrNull { it.name == backendName }
        ?: selected?.backends?.firstOrNull { it == BackendKind.GPU }
        ?: selected?.backends?.firstOrNull()

    var temperature by rememberSaveable { mutableFloatStateOf(ModelRunSettings.DEFAULT_TEMPERATURE.toFloat()) }
    var topP by rememberSaveable { mutableFloatStateOf(ModelRunSettings.DEFAULT_TOP_P.toFloat()) }
    var topK by rememberSaveable { mutableIntStateOf(ModelRunSettings.DEFAULT_TOP_K) }
    var contextTokens by rememberSaveable { mutableIntStateOf(ModelRunSettings.DEFAULT_CONTEXT_TOKENS) }
    var thinkingBudget by rememberSaveable { mutableIntStateOf(TurnPolicy.LIVE_THINKING_BUDGET_TOKENS) }
    var actionOutput by rememberSaveable { mutableIntStateOf(TurnPolicy.MAX_OUTPUT_TOKENS) }
    var journalOutput by rememberSaveable { mutableIntStateOf(TurnPolicy.MAX_OUTPUT_TOKENS_JOURNAL) }
    var replyDelaySeconds by rememberSaveable {
        mutableIntStateOf((WorldClock.DEFAULT_REPLY_DELAY_MS / WorldClock.REPLY_DELAY_STEP_MS).toInt())
    }
    var actionFormatName by rememberSaveable { mutableStateOf(ResidentActionFormat.NATIVE_TOOL_CALLS.name) }
    val actionFormat = ResidentActionFormat.entries.firstOrNull { it.name == actionFormatName }
        ?: ResidentActionFormat.NATIVE_TOOL_CALLS
    var updateVoiceName by rememberSaveable { mutableStateOf(ResidentUpdateVoice.SECOND_PERSON.name) }
    val updateVoice = ResidentUpdateVoice.entries.firstOrNull { it.name == updateVoiceName }
        ?: ResidentUpdateVoice.SECOND_PERSON
    var showModelPicker by remember { mutableStateOf(false) }
    val appContext = LocalContext.current
    var worldConfig by remember {
        mutableStateOf(WorldConfig.DEFAULT.withThingDefaults(ThingDefaultsStore.load(appContext)))
    }
    var bodyConfig by remember { mutableStateOf(BodyDefaultsStore.load(appContext)) }
    var promptConfig by remember { mutableStateOf(PromptDefaultsStore.load(appContext)) }
    var promptStatus by remember { mutableStateOf<String?>(null) }
    var thingDefaultsStatus by remember { mutableStateOf<String?>(null) }
    var bodyDefaultsStatus by remember { mutableStateOf<String?>(null) }
    var secondPromptConfig by remember { mutableStateOf(promptConfig) }
    var secondBodyConfig by remember { mutableStateOf(bodyConfig) }
    var primaryPresetId by rememberSaveable { mutableStateOf("default") }
    var secondPresetId by rememberSaveable { mutableStateOf("default") }
    var editingResidentId by rememberSaveable { mutableStateOf("resident_1") }
    var modelExpanded by rememberSaveable { mutableStateOf(true) }
    var promptExpanded by rememberSaveable { mutableStateOf(false) }
    var worldExpanded by rememberSaveable { mutableStateOf(false) }
    var bodyExpanded by rememberSaveable { mutableStateOf(false) }

    val modelContext = selected?.contextTokens ?: ModelRunSettings.DEFAULT_CONTEXT_TOKENS
    val minContext = ModelRunSettings.MIN_CONTEXT_TOKENS
    val context = contextTokens.coerceIn(minContext, modelContext.coerceAtLeast(minContext))
    LaunchedEffect(modelContext) {
        if (contextTokens > modelContext) contextTokens = modelContext
    }
    val maxOutput = (context - ModelRunSettings.PROMPT_RESERVE_TOKENS)
        .coerceIn(ModelRunSettings.MIN_OUTPUT_CAP, ModelRunSettings.MAX_OUTPUT_CAP)
    val thinkingAllowed = selected?.liveThinking == true
    val thinkingMax = if (thinkingAllowed) {
        minOf(ModelRunSettings.MAX_THINKING_BUDGET, maxOutput - TurnPolicy.MIN_TOOL_CALL_TOKENS).coerceAtLeast(0)
    } else {
        0
    }
    val thinkingNow = if (thinkingAllowed) thinkingBudget.coerceIn(0, thinkingMax) else 0
    val minOutput = thinkingNow + TurnPolicy.MIN_TOOL_CALL_TOKENS
    val actionNow = actionOutput.coerceIn(minOutput, maxOutput.coerceAtLeast(minOutput))
    val journalNow = journalOutput.coerceIn(minOutput, maxOutput.coerceAtLeast(minOutput))
    val temperatureNow = temperature.coerceIn(
        ModelRunSettings.MIN_TEMPERATURE.toFloat(), ModelRunSettings.MAX_TEMPERATURE.toFloat(),
    )
    val topPNow = topP.coerceIn(ModelRunSettings.MIN_TOP_P.toFloat(), ModelRunSettings.MAX_TOP_P.toFloat())
    val topKNow = topK.coerceIn(ModelRunSettings.MIN_TOP_K, ModelRunSettings.MAX_TOP_K)
    val minReplyDelay = (WorldClock.MIN_REPLY_DELAY_MS / WorldClock.REPLY_DELAY_STEP_MS).toInt()
    val maxReplyDelay = (WorldClock.MAX_REPLY_DELAY_MS / WorldClock.REPLY_DELAY_STEP_MS).toInt()
    val replyDelayNow = replyDelaySeconds.coerceIn(minReplyDelay, maxReplyDelay)
    val settings = ModelRunSettings(
        temperature = temperatureNow.toDouble(),
        topP = topPNow.toDouble(),
        topK = topKNow,
        contextTokens = context,
        thinkingBudgetTokens = thinkingNow,
        actionMaxOutputTokens = actionNow,
        journalMaxOutputTokens = journalNow,
    ).let { raw -> if (selected != null) raw.effective(selected) else raw }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                "Sandbox world",
                fontWeight = FontWeight.SemiBold,
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                "Action format: ${actionFormat.label}. Update voice: ${updateVoice.label}. Clock: 15-minute turns, 96 turns per day. " +
                    "Reply pacing: ${replyDelayNow} s delay after each reply ends (real time only; advances no in-world time).",
                style = MaterialTheme.typography.bodySmall,
            )
            val canCreate = !ui.hasWorld && installed.isNotEmpty()
            Text("Action format (locked at world creation)", style = MaterialTheme.typography.labelLarge)
            OptionButtons(
                options = ResidentActionFormat.entries.map { it.name to it.label },
                selected = actionFormat.name,
                enabled = canCreate,
            ) { actionFormatName = it }
            Text(actionFormat.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("Update voice (locked at world creation)", style = MaterialTheme.typography.labelLarge)
            OptionButtons(
                options = ResidentUpdateVoice.entries.map { it.name to it.label },
                selected = updateVoice.name,
                enabled = canCreate,
            ) { updateVoiceName = it }
            Text(updateVoice.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (installed.isEmpty()) {
                Text(
                    "No model is installed. Download one on the Model Shelf tab, then pick it here.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            OutlinedButton(
                onClick = { showModelPicker = true },
                enabled = installed.isNotEmpty() && canCreate,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Model: ${selected?.displayName ?: if (installed.isEmpty()) "none installed" else "choose an installed model"}")
            }
            if (selected != null) {
                Text(
                    "${selected.family.label} · ${selected.variant.label} · context limit ${selected.contextTokens} tokens · " +
                        (if (selected.liveThinking) "thinking supported" else "thinking not supported"),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text("Backend", style = MaterialTheme.typography.labelLarge)
                OptionButtons(
                    options = selected.backends.map { it.name to it.label },
                    selected = backend?.name.orEmpty(),
                    enabled = canCreate,
                ) { backendName = it }
            }
            CreationSection(
                title = "Model parameters",
                subtitle = "Sampler, context, thinking budget, output budgets, reply pacing, seed",
                expanded = modelExpanded,
                enabled = canCreate,
                onToggle = { modelExpanded = !modelExpanded },
            ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Generation settings (saved with this world)", style = MaterialTheme.typography.labelLarge)
            SettingSlider(
                label = "Temperature",
                valueText = String.format(Locale.US, "%.2f", temperatureNow),
                value = temperatureNow,
                min = ModelRunSettings.MIN_TEMPERATURE.toFloat(),
                max = ModelRunSettings.MAX_TEMPERATURE.toFloat(),
                enabled = canCreate,
            ) { raw ->
                temperature = ((raw * 10f).roundToInt() / 10f)
                    .coerceIn(ModelRunSettings.MIN_TEMPERATURE.toFloat(), ModelRunSettings.MAX_TEMPERATURE.toFloat())
            }
            SettingSlider(
                label = "Top P",
                valueText = String.format(Locale.US, "%.2f", topPNow),
                value = topPNow,
                min = ModelRunSettings.MIN_TOP_P.toFloat(),
                max = ModelRunSettings.MAX_TOP_P.toFloat(),
                enabled = canCreate,
            ) { raw ->
                topP = ((raw * 20f).roundToInt() / 20f)
                    .coerceIn(ModelRunSettings.MIN_TOP_P.toFloat(), ModelRunSettings.MAX_TOP_P.toFloat())
            }
            SettingSlider(
                label = "Top K",
                valueText = "$topKNow",
                value = topKNow.toFloat(),
                min = ModelRunSettings.MIN_TOP_K.toFloat(),
                max = ModelRunSettings.MAX_TOP_K.toFloat(),
                enabled = canCreate,
            ) { raw -> topK = raw.roundToInt().coerceIn(ModelRunSettings.MIN_TOP_K, ModelRunSettings.MAX_TOP_K) }
            if (modelContext > minContext) {
                SettingSlider(
                    label = "Context window",
                    valueText = "$context tokens",
                    value = context.toFloat(),
                    min = minContext.toFloat(),
                    max = modelContext.toFloat(),
                    enabled = canCreate,
                ) { raw ->
                    contextTokens = ((raw / 1024f).roundToInt() * 1024).coerceIn(minContext, modelContext)
                }
            } else {
                Text("Context window: $context tokens (model limit)", style = MaterialTheme.typography.bodySmall)
            }
            if (thinkingAllowed && thinkingMax > 0) {
                SettingSlider(
                    label = "Thinking budget",
                    valueText = "$thinkingNow tokens",
                    value = thinkingNow.toFloat(),
                    min = 0f,
                    max = thinkingMax.toFloat(),
                    enabled = canCreate,
                ) { raw ->
                    val next = ((raw / 64f).roundToInt() * 64).coerceIn(0, thinkingMax)
                    thinkingBudget = next
                    val minReply = next + TurnPolicy.MIN_TOOL_CALL_TOKENS
                    if (actionOutput < minReply) actionOutput = minReply.coerceAtMost(maxOutput)
                    if (journalOutput < minReply) journalOutput = minReply.coerceAtMost(maxOutput)
                }
            } else {
                Text("Thinking budget: 0 tokens (thinking off for this model)", style = MaterialTheme.typography.bodySmall)
            }
            SettingSlider(
                label = "Action output budget (thinking + reply)",
                valueText = "$actionNow tokens · reply room ${(actionNow - thinkingNow).coerceAtLeast(0)}",
                value = actionNow.toFloat(),
                min = minOutput.toFloat(),
                max = maxOutput.toFloat(),
                enabled = canCreate,
            ) { raw ->
                actionOutput = ((raw / 64f).roundToInt() * 64).coerceIn(minOutput, maxOutput)
            }
            SettingSlider(
                label = "Journal output budget (thinking + reply)",
                valueText = "$journalNow tokens · reply room ${(journalNow - thinkingNow).coerceAtLeast(0)}",
                value = journalNow.toFloat(),
                min = minOutput.toFloat(),
                max = maxOutput.toFloat(),
                enabled = canCreate,
            ) { raw ->
                journalOutput = ((raw / 64f).roundToInt() * 64).coerceIn(minOutput, maxOutput)
            }
            Text(
                "These values load into LiteRT-LM: sampler, context size, thinking budget, and max output tokens. " +
                    "Thinking tokens count against the output budget.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text("Reply pacing (real time, saved with this world)", style = MaterialTheme.typography.labelLarge)
            SettingSlider(
                label = "Reply delay after each reply ends",
                valueText = "$replyDelayNow s · range $minReplyDelay-$maxReplyDelay s, step 1 s",
                value = replyDelayNow.toFloat(),
                min = minReplyDelay.toFloat(),
                max = maxReplyDelay.toFloat(),
                enabled = canCreate,
            ) { raw -> replyDelaySeconds = raw.roundToInt().coerceIn(minReplyDelay, maxReplyDelay) }
            Text(
                "The next prompt waits this many real seconds after Gemma finishes a reply. It advances no in-world time. " +
                    "The value locks when the sandbox world is created.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = seedText,
                onValueChange = { seedText = it.filter { ch -> ch.isDigit() || ch == '-' }.take(12) },
                label = { Text("Seed") },
                singleLine = true,
                enabled = canCreate,
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                "Resident names are edited in the resident menu on the Observer tab.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(
                onClick = {
                    temperature = ModelRunSettings.DEFAULT_TEMPERATURE.toFloat()
                    topP = ModelRunSettings.DEFAULT_TOP_P.toFloat()
                    topK = ModelRunSettings.DEFAULT_TOP_K
                    contextTokens = ModelRunSettings.DEFAULT_CONTEXT_TOKENS
                    thinkingBudget = TurnPolicy.LIVE_THINKING_BUDGET_TOKENS
                    actionOutput = TurnPolicy.MAX_OUTPUT_TOKENS
                    journalOutput = TurnPolicy.MAX_OUTPUT_TOKENS_JOURNAL
                    replyDelaySeconds = (WorldClock.DEFAULT_REPLY_DELAY_MS / WorldClock.REPLY_DELAY_STEP_MS).toInt()
                    seedText = "1"
                },
                enabled = canCreate,
            ) { Text("Reset model parameters to defaults") }
            }
            }
            CreationSection(
                title = "Prompt builder",
                subtitle = "Editable prompt text, tools visible/hidden, offered verbs, save as new default",
                expanded = promptExpanded,
                enabled = canCreate,
                onToggle = { promptExpanded = !promptExpanded },
            ) {
                // Live preview = exact runtime assembled seed prompt for the current creation values.
                val primaryPromptsSelected = editingResidentId == "resident_1"
                val promptPreview = remember(
                    seedText, worldConfig, bodyConfig, secondPromptConfig, secondBodyConfig,
                    actionFormat, updateVoice, promptConfig,
                    primaryPresetId, secondPresetId, editingResidentId,
                ) {
                    runCatching {
                        val seed = seedText.toLongOrNull() ?: 1L
                        val previewState = WorldGenerator.create(
                            "test_village",
                            WorldKind.TEST,
                            seed,
                            worldConfig.withPrompts(promptConfig),
                            bodyConfig,
                            residentName = null,
                            secondPrompts = secondPromptConfig,
                            secondBody = secondBodyConfig,
                            promptPresetId = primaryPresetId,
                            secondPromptPresetId = secondPresetId,
                        ).perspective(editingResidentId)
                        val assembled = ResidentPrompts.buildSeedFrame(
                            previewState,
                            emptyList(),
                            actionFormat,
                            updateVoice,
                        ).text
                        PromptPreviewData(
                            residentName = previewState.resident.name.trim(),
                            sectionDefaults = ResidentPrompts.promptSectionDefaults(previewState, actionFormat, updateVoice),
                            assembledPrompt = assembled,
                        )
                    }.getOrNull()
                }
                val promptData = promptPreview ?: PromptPreviewData(
                    residentName = "",
                    sectionDefaults = PromptSectionDefaults("", "", "", "", "", ""),
                    assembledPrompt = "",
                )
                ResidentEditSelector(
                    selectedId = editingResidentId,
                    labels = listOf("resident_1" to "Resident 1 (primary)", "resident_2" to "Resident 2"),
                    onSelect = { editingResidentId = it; promptStatus = null },
                )
                AdvancedPromptPanel(
                    prompts = if (primaryPromptsSelected) promptConfig else secondPromptConfig,
                    presetId = if (primaryPromptsSelected) primaryPresetId else secondPresetId,
                    voice = updateVoice,
                    residentName = promptData.residentName,
                    sectionDefaults = promptData.sectionDefaults,
                    assembledPrompt = promptData.assembledPrompt,
                    enabled = canCreate,
                    status = promptStatus,
                    onChange = {
                        if (primaryPromptsSelected) promptConfig = it.normalized() else secondPromptConfig = it.normalized()
                        promptStatus = null
                    },
                    onApplyPreset = { preset: PromptPreset ->
                        if (primaryPromptsSelected) {
                            promptConfig = promptConfig.withPreset(preset).normalized()
                            primaryPresetId = preset.id
                            worldConfig = worldConfig.withBodyRules(preset.bodyToggles)
                        } else {
                            secondPromptConfig = secondPromptConfig.withPreset(preset).normalized()
                            secondPresetId = preset.id
                        }
                        promptStatus = "Applied preset ${preset.label} to " +
                            (if (primaryPromptsSelected) "Resident 1" else "Resident 2") + ". All fields and toggles stay editable."
                    },
                    onSaveDefault = {
                        val chosen = if (primaryPromptsSelected) promptConfig else secondPromptConfig
                        PromptDefaultsStore.save(appContext, chosen)
                        promptStatus = "Saved this prompt set as the new creation default. It applies to new worlds only."
                    },
                    onResetFactory = {
                        if (primaryPromptsSelected) {
                            promptConfig = PromptConfig()
                            primaryPresetId = "default"
                            PromptDefaultsStore.clear(appContext)
                            promptStatus = "Resident 1 prompt fields reset to factory defaults. The saved creation default is cleared."
                        } else {
                            secondPromptConfig = PromptConfig()
                            secondPresetId = "default"
                            promptStatus = "Resident 2 prompt fields reset to factory defaults."
                        }
                    },
                )
            }
            CreationSection(
                title = "World parameters",
                subtitle = "Thing cards, weather, multipliers, pacing, sizes and 2B-stored fields",
                expanded = worldExpanded,
                onToggle = { worldExpanded = !worldExpanded },
            ) {
                WorldGenerationPanel(
                    worldConfig = worldConfig,
                    bodyConfig = bodyConfig,
                    enabled = canCreate,
                    thingDefaultsStatus = thingDefaultsStatus,
                    onWorldChange = {
                        worldConfig = it
                        thingDefaultsStatus = null
                    },
                    onBodyChange = { bodyConfig = it },
                    onSaveThingDefaults = {
                        ThingDefaultsStore.save(appContext, worldConfig.thingDefaults())
                        thingDefaultsStatus = "Saved the current thing cards and examine descriptions as your defaults for new worlds."
                    },
                    onResetThingDefaults = {
                        val hadSaved = ThingDefaultsStore.hasSaved(appContext)
                        worldConfig = worldConfig.withThingDefaults(ThingDefaultsStore.load(appContext))
                        thingDefaultsStatus = if (hadSaved) {
                            "Thing cards and examine descriptions reset to your saved defaults."
                        } else {
                            "No saved thing defaults yet. Thing cards and examine descriptions reset to factory defaults."
                        }
                    },
                    onFactoryResetThingDefaults = {
                        ThingDefaultsStore.clear(appContext)
                        worldConfig = worldConfig.withThingDefaults(WorldThingDefaults.FACTORY)
                        thingDefaultsStatus = "Saved thing defaults cleared. Thing cards and examine descriptions reset to factory defaults."
                    },
                    onReset = {
                        val defaults = BodyRuleConfig()
                        val factory = WorldGenConfig()
                        // Keep the current card values; the card buttons handle saved and factory resets.
                        val generation = factory.copy(
                            names = worldConfig.generation.names,
                            examine = worldConfig.generation.examine,
                            food = worldConfig.generation.food,
                            itemSizes = worldConfig.generation.itemSizes,
                        )
                        worldConfig = worldConfig.copy(
                            generation = generation,
                            phenomena = worldConfig.phenomena,
                        )
                        bodyConfig = bodyConfig.copy(
                            sightRadius = defaults.sightRadius,
                            takeReachTiles = defaults.takeReachTiles,
                        )
                        thingDefaultsStatus = null
                    },
                )
            }
            CreationSection(
                title = "Body parameters",
                subtitle = "Stat names, starting values, rates, costs, thresholds, sensation/refusal text, recovery, save as my defaults",
                expanded = bodyExpanded,
                enabled = canCreate,
                onToggle = { bodyExpanded = !bodyExpanded },
            ) {
                val primaryBodySelected = editingResidentId == "resident_1"
                val selectedBody = if (primaryBodySelected) bodyConfig else secondBodyConfig
                ResidentEditSelector(
                    selectedId = editingResidentId,
                    labels = listOf("resident_1" to "Resident 1 (primary)", "resident_2" to "Resident 2"),
                    onSelect = { editingResidentId = it; bodyDefaultsStatus = null },
                )
                BodyParametersPanel(
                    body = selectedBody,
                    energyEnabled = worldConfig.body.energyEnabled,
                    hungerEnabled = worldConfig.body.hungerEnabled,
                    enabled = canCreate,
                    defaultsStatus = bodyDefaultsStatus,
                    onBodyChange = {
                        if (primaryBodySelected) bodyConfig = it else secondBodyConfig = it
                    },
                    onTogglesChange = { worldConfig = worldConfig.withBodyRules(it) },
                    onSaveDefaults = {
                        BodyDefaultsStore.save(appContext, selectedBody)
                        bodyDefaultsStatus = "Saved the current body parameters and sensation/refusal texts as your defaults for new worlds."
                    },
                    onResetDefaults = {
                        val hadSaved = BodyDefaultsStore.hasSaved(appContext)
                        val loaded = BodyDefaultsStore.load(appContext)
                        if (primaryBodySelected) bodyConfig = loaded else secondBodyConfig = loaded
                        bodyDefaultsStatus = if (hadSaved) {
                            "Body parameters reset to your saved defaults."
                        } else {
                            "No saved body defaults yet. Body parameters reset to factory defaults."
                        }
                    },
                    onReset = {
                        if (primaryBodySelected) {
                            BodyDefaultsStore.clear(appContext)
                            bodyConfig = BodyRuleConfig()
                            bodyDefaultsStatus = "Saved body defaults cleared. Body parameters reset to factory defaults."
                        } else {
                            secondBodyConfig = BodyRuleConfig()
                            bodyDefaultsStatus = "Resident 2 body parameters reset to factory defaults."
                        }
                    },
                )
            }
            Button(
                onClick = {
                    val model = selected
                    val chosen = backend
                    if (model != null && chosen != null) {
                        seedText.toLongOrNull()?.let {
                            runCatching {
                                coordinator.createWorld(
                                    it, model.id, chosen, settings,
                                    replyDelayNow.toLong() * WorldClock.REPLY_DELAY_STEP_MS,
                                    actionFormat,
                                    updateVoice,
                                    worldConfig.withPrompts(promptConfig),
                                    bodyConfig,
                                    residentName = null,
                                    secondPrompts = secondPromptConfig,
                                    secondBody = secondBodyConfig,
                                    promptPresetId = primaryPresetId,
                                    secondPromptPresetId = secondPresetId,
                                )
                            }.onFailure { error -> promptStatus = "Could not create world: ${error.message ?: error.javaClass.simpleName}" }
                        }
                    }
                },
                enabled = canCreate && selected != null && backend != null && seedText.toLongOrNull() != null,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (ui.hasWorld) "World params are set once" else "Create sandbox world")
            }
            val rec = ui.record
            if (rec != null) {
                val fresh = rec.meta.stopped && rec.meta.lastProcessedSlot < 0L
                val worldModelInstalled = installed.any { it.id == rec.meta.modelId }
                when {
                    ui.paused -> Text("Status: paused. Resume from the Observer tab with a reason.", style = MaterialTheme.typography.bodyMedium)
                    ui.running -> Text("Status: running at ${WorldClock.shortLabel(rec.state.slot)}.", style = MaterialTheme.typography.bodyMedium)
                    fresh -> {
                        Button(
                            onClick = { coordinator.startFresh() },
                            enabled = worldModelInstalled,
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text("Start simulation") }
                        Text(
                            "The first round runs now, then one turn every 15 in-world minutes while awake. " +
                                "The clock ticks every second so thinking and action time count; sleep skips night turns.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    else -> Text("Status: stopped. Resume from the Observer tab with a reason.", style = MaterialTheme.typography.bodyMedium)
                }
                val worldSettings = if (ModelCatalog.byId(rec.meta.modelId) != null) {
                    rec.meta.settings.effective(ModelCatalog.require(rec.meta.modelId))
                } else {
                    rec.meta.settings
                }
                Text(
                    "World ${rec.meta.worldId} · model ${rec.meta.modelId} · backend ${rec.meta.backend} · " +
                        "action format ${ResidentActionFormat.fromStored(rec.meta.actionFormat).label} (${rec.meta.actionFormat}, locked) · " +
                        "update voice ${ResidentUpdateVoice.fromStored(rec.meta.updateVoice).label} (${rec.meta.updateVoice}, locked) · " +
                        "seed ${rec.state.seed} · reply delay ${WorldClock.replyDelayLabel(rec.meta.replyDelayMs)} (locked)",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    "Sampling temp ${String.format(Locale.US, "%.2f", worldSettings.temperature)} · " +
                        "top_p ${String.format(Locale.US, "%.2f", worldSettings.topP)} · top_k ${worldSettings.topK} · " +
                        "context ${worldSettings.contextTokens} · thinking ${worldSettings.thinkingBudgetTokens} · " +
                        "output ${worldSettings.actionMaxOutputTokens}/${worldSettings.journalMaxOutputTokens}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    "Locked world params: ${rec.state.config.generation.summary(rec.state.body)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                rec.state.allResidents().forEach { resident ->
                    Text(
                        "${resident.name} · preset ${resident.promptPresetId} · prompt params: ${resident.prompts.summary()}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    "State hash ${rec.stateHash.take(16)}…",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }

    if (showModelPicker) {
        AlertDialog(
            onDismissRequest = { showModelPicker = false },
            title = { Text("Choose installed model") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    for (candidate in installed) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    selectedModelId = candidate.id
                                    showModelPicker = false
                                }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = candidate.id == selectedModelId,
                                onClick = {
                                    selectedModelId = candidate.id
                                    showModelPicker = false
                                },
                            )
                            Column(Modifier.weight(1f)) {
                                Text(candidate.displayName, style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    "${candidate.family.label} · ${candidate.variant.label} · " +
                                        "${candidate.backends.joinToString("/") { it.label }} · context ${candidate.contextTokens}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showModelPicker = false }) { Text("Close") } },
        )
    }
}

@Composable
private fun SettingSlider(
    label: String,
    valueText: String,
    value: Float,
    min: Float,
    max: Float,
    enabled: Boolean,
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
private fun WatchSummaryCard(record: WorldRecord, ui: WorldUiState) {
    val state = record.state
    val selectedId = ui.selectedResidentId ?: state.resident.id
    val focused = state.residentById(selectedId) ?: state.resident
    val viewState = state.perspective(focused.id)
    val hour = WorldClock.hourOf(state.slot)
    val weather = state.config.phenomena.labelFor(WorldWeather.weatherAt(state))
    val map = remember(state.seed) { WorldGenerator.map(state.seed) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                "${WorldClock.clockLabel(state.slot)} · ${WorldClock.periodLabel(hour)} · $weather",
                fontWeight = FontWeight.SemiBold,
                style = MaterialTheme.typography.titleMedium,
            )
            val status = when {
                ui.paused -> "paused"
                ui.stopped -> "stopped"
                else -> "running"
            }
            Text(
                "Status: $status" + (ui.activeTurnId?.let { " · active turn $it" } ?: ""),
                style = MaterialTheme.typography.bodySmall,
            )
            val focusedHome = state.homeTileFor(focused)
            val atHome = focused.x == focusedHome.x && focused.y == focusedHome.y
            Text(
                "${focused.name} at (${focused.x}, ${focused.y})" +
                    (if (atHome) ", at the small hole in the rocks, dry" else "") +
                    " on ${state.config.generation.terrainLabel(map.terrainAt(focused.x, focused.y))}" +
                    (if (focused.paused) " · paused" else "") + ".",
                style = MaterialTheme.typography.bodyMedium,
            )
            val ownerBody = focused.body
            val stats = ArrayList<String>()
            if (state.config.body.energyEnabled) stats += "${ownerBody.statName("energy", "Energy")} ${focused.energy}/100"
            if (state.config.body.hungerEnabled) stats += "${ownerBody.statName("hunger", "Hunger")} ${focused.hunger}/100"
            stats += "${ownerBody.statName("health", "Health")} ${focused.health}/100"
            Text(stats.joinToString(" · "), style = MaterialTheme.typography.bodyMedium)
            WorldRules.activityLine(viewState, map)?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            Text("Carrying: ${WorldRules.inventorySummary(viewState)}", style = MaterialTheme.typography.bodySmall)
            val actionMinutes = state.config.generation.minutesPerActionReply
            Text(
                "Flat time: each action reply advances $actionMinutes in-world minutes · information-only reply +0 · " +
                    "second consecutive information-only reply +$actionMinutes · physics refusal +0 first, +$actionMinutes second in a row, " +
                    "no effort energy cost · sleep resolves to wake in one reply · " +
                    "${WorldClock.replyDelayLabel(record.meta.replyDelayMs)} reply delay after each reply ends (real time only)",
                style = MaterialTheme.typography.bodySmall,
            )
            ClockTickText(record, ui)
            Text(
                "Model text and chain of thought are stored for the observer only.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ClockTickText(record: WorldRecord, ui: WorldUiState) {
    val meta = record.meta
    val now by produceState(initialValue = System.currentTimeMillis()) {
        while (true) {
            value = System.currentTimeMillis()
            delay(1000L)
        }
    }
    val text = when {
        ui.paused -> "World clock paused at ${WorldClock.clockLabel(record.state.slot)}."
        ui.stopped -> "World clock stopped at ${WorldClock.clockLabel(record.state.slot)}."
        now >= meta.nextSlotDueMs -> "World clock ${WorldClock.clockLabel(record.state.slot)} · reply due now"
        else -> {
            val remain = (meta.nextSlotDueMs - now + 999L) / 1000L
            "World clock ${WorldClock.clockLabel(record.state.slot)} · next prompt in $remain sec " +
                "(reply delay ${WorldClock.replyDelayLabel(meta.replyDelayMs)})"
        }
    }
    Text(text, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
}

@Composable
fun WorldMapCard(state: WorldState, selectedResidentId: String? = null) {
    val cells = remember(state.seed) { WorldGenerator.terrain(state.seed) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Map (64×64)", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleSmall)
            Canvas(Modifier.fillMaxWidth().aspectRatio(1f)) {
                val cell = size.width / WORLD_SIZE
                for (y in 0 until WORLD_SIZE) {
                    for (x in 0 until WORLD_SIZE) {
                        val color = when (cells[y * WORLD_SIZE + x]) {
                            'W' -> Color(0xFF5B8FB9)
                            'R' -> Color(0xFF6FA8C9)
                            'S' -> Color(0xFFD9C79A)
                            'M' -> Color(0xFF9DC183)
                            'O' -> Color(0xFF4E7A51)
                            'P' -> Color(0xFFC2A878)
                            'C' -> Color(0xFF8C8C8C)
                            'V' -> Color(0xFFB5B5B5)
                            'H' -> Color(0xFFE6D3A3)
                            'B' -> Color(0xFF8B5A2B)
                            else -> Color.Gray
                        }
                        drawRect(color, topLeft = Offset(x * cell, y * cell), size = Size(cell + 0.5f, cell + 0.5f))
                    }
                }
                for (node in state.nodes) {
                    val color = when (node.kind.name) {
                        "BERRY_BUSH" -> Color(0xFFB3261E)
                        "DEAD_BRANCH" -> Color(0xFF6D4C2F)
                        "FIBER_PLANT" -> Color(0xFFD4C84A)
                        else -> Color(0xFF7D7D7D)
                    }
                    if (node.amount > 0) {
                        drawCircle(color, radius = cell * 0.18f, center = Offset((node.x + 0.5f) * cell, (node.y + 0.5f) * cell))
                    }
                }
                for (placed in state.placed) {
                    if (placed.kind == PlacedKind.GROUND_ITEM && placed.itemId == "fallen_stick" && placed.count > 0) {
                        drawCircle(
                            Color(0xFF6D4C2F),
                            radius = cell * 0.18f,
                            center = Offset((placed.x + 0.5f) * cell, (placed.y + 0.5f) * cell),
                        )
                    } else if (placed.kind == PlacedKind.SNARE) {
                        drawCircle(
                            Color(0xFFE67E22),
                            radius = cell * 0.22f,
                            center = Offset((placed.x + 0.5f) * cell, (placed.y + 0.5f) * cell),
                        )
                    }
                }
                for (animal in state.animals) {
                    if (!animal.alive || animal.hiding) continue
                    val color = when (animal.kind) {
                        com.gemmavillage.core.world.AnimalKind.RABBIT -> Color(0xFFF5E6CA)
                        com.gemmavillage.core.world.AnimalKind.BIRD -> Color(0xFF8E44AD)
                        com.gemmavillage.core.world.AnimalKind.FISH -> Color(0xFF00BCD4)
                        com.gemmavillage.core.world.AnimalKind.INSECTS -> Color(0xFF555555)
                    }
                    drawCircle(color, radius = cell * 0.2f, center = Offset((animal.x + 0.5f) * cell, (animal.y + 0.5f) * cell))
                }
                val homeTiles = state.allResidents().map { state.homeTileFor(it) }.distinct()
                for (homeTile in homeTiles) {
                    drawRect(
                        Color(0xFF1F3A93),
                        topLeft = Offset(homeTile.x * cell, homeTile.y * cell),
                        size = Size(cell, cell),
                        style = Stroke(width = 1.6f),
                    )
                }
                val selected = selectedResidentId ?: state.resident.id
                for (resident in state.allResidents()) {
                    val center = Offset((resident.x + 0.5f) * cell, (resident.y + 0.5f) * cell)
                    if (resident.id == selected) {
                        drawCircle(Color.White, radius = cell * 0.38f, center = center)
                        drawCircle(Color.Black, radius = cell * 0.2f, center = center)
                    } else {
                        drawCircle(Color(0xFF444444), radius = cell * 0.3f, center = center)
                        drawCircle(Color.White, radius = cell * 0.14f, center = center)
                    }
                }
            }
            Text(
                "Green grass · dark green trees · grey rocks and upper rocks · tan path · sand shore · blue water and stream · brown broken platform · " +
                    "dots: berries, wood, fiber, stone, animals, snares · blue squares: dry holes · white/black dot: viewed resident · grey dot: other resident",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun SectionCard(title: String, lines: List<String>) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleSmall)
            if (lines.isEmpty()) {
                Text("(none)", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                lines.forEach { line -> Text(line, style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
}

@Composable
private fun MessageCard(message: String, isError: Boolean) {
    Card(Modifier.fillMaxWidth()) {
        Text(
            message,
            modifier = Modifier.padding(12.dp),
            style = MaterialTheme.typography.bodySmall,
            color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
        )
    }
}

// ---------------------------------------------------------------------------------------------
// Observer window
// ---------------------------------------------------------------------------------------------

private enum class ObserverAction(val label: String) {
    PAUSE("Pause world"),
    STOP_TURN("Stop turn"),
    STOP_SIMULATION("Stop simulation"),
    RESUME("Resume"),
}

/** Chronological observer turn list: new turns append below, never prepend above the reader. */
internal fun observerVisibleTurns(turns: List<TurnRecord>, selectedResidentId: String?): List<TurnRecord> =
    selectedResidentId?.let { id -> turns.filter { it.residentId == id } } ?: turns

@Composable
fun ObserverScreen(
    container: AppContainer,
    coordinator: WorldCoordinator,
) {
    val ui by coordinator.ui.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf<ObserverAction?>(null) }
    var reason by remember { mutableStateOf("") }
    var exportMessage by remember { mutableStateOf<String?>(null) }
    var backupMessage by remember { mutableStateOf<String?>(null) }
    val listState = rememberLazyListState()
    val visibleTurns = remember(ui.turns, ui.selectedResidentId) {
        observerVisibleTurns(ui.turns, ui.selectedResidentId)
    }

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item { ObserverControlsCard(ui) { action -> pending = action; reason = "" } }
        item {
            OutlinedButton(
                onClick = {
                    scope.launch {
                        val saved = runCatching {
                            val text = withContext(Dispatchers.IO) { coordinator.exportRunLog() }
                            withContext(Dispatchers.IO) {
                                RunLogShare.saveExport(context, coordinator.repo.worldId, text)
                            }
                        }
                        exportMessage = saved.fold(
                            onSuccess = { "Run log saved: ${it.displayPath} (${it.fileName}) [${it.storageNote}]" },
                            onFailure = { "Could not save run log: ${it.message ?: it.javaClass.simpleName}" },
                        )
                    }
                },
                enabled = ui.hasWorld,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Save run log (.txt) to Downloads") }
        }
        item {
            OutlinedButton(
                onClick = {
                    scope.launch {
                        val shared = runCatching {
                            val text = withContext(Dispatchers.IO) { coordinator.exportRunLog() }
                            val file = withContext(Dispatchers.IO) {
                                RunLogShare.writeExport(context, coordinator.repo.worldId, text)
                            }
                            RunLogShare.share(context, file)
                            file
                        }
                        exportMessage = shared.fold(
                            onSuccess = { "Run log ready to share: ${it.name}" },
                            onFailure = { "Could not open the share sheet: ${it.message ?: it.javaClass.simpleName}" },
                        )
                    }
                },
                enabled = ui.hasWorld,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Share run log (.txt) — separate option") }
        }
        item {
            OutlinedButton(
                onClick = {
                    scope.launch {
                        val saved = runCatching {
                            val json = withContext(Dispatchers.IO) { coordinator.exportBackup() }
                            withContext(Dispatchers.IO) {
                                RunLogShare.saveBackup(context, coordinator.repo.worldId, json)
                            }
                        }
                        backupMessage = saved.fold(
                            onSuccess = { "World backup saved: ${it.displayPath} (${it.fileName}) [${it.storageNote}]" },
                            onFailure = { "Could not save world backup: ${it.message ?: it.javaClass.simpleName}" },
                        )
                    }
                },
                enabled = ui.hasWorld,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Save world backup (.json) to Downloads") }
        }
        item {
            OutlinedButton(
                onClick = {
                    scope.launch {
                        val shared = runCatching {
                            val json = withContext(Dispatchers.IO) { coordinator.exportBackup() }
                            val file = withContext(Dispatchers.IO) {
                                RunLogShare.writeBackup(context, coordinator.repo.worldId, json)
                            }
                            RunLogShare.shareBackup(context, file)
                            file
                        }
                        backupMessage = shared.fold(
                            onSuccess = { "World backup ready to share: ${it.name}" },
                            onFailure = { "Could not open the share sheet: ${it.message ?: it.javaClass.simpleName}" },
                        )
                    }
                },
                enabled = ui.hasWorld,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Share world backup (.json, off-device)") }
        }
        exportMessage?.let { message -> item { MessageCard(message, isError = false) } }
        backupMessage?.let { message -> item { MessageCard(message, isError = false) } }
        ui.error?.let { message -> item { MessageCard(message, isError = true) } }
        ui.notice?.let { message -> item { MessageCard(message, isError = false) } }
        val rec = ui.record
        if (rec != null) {
            item {
                Text(
                    "Read-only observer window. Reading anything here changes no state and enters no prompt or public log.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            item {
                ResidentSwitcherCard(
                    state = rec.state,
                    selectedId = ui.selectedResidentId,
                    onSelect = { coordinator.selectResident(it) },
                    onTogglePause = { id, paused ->
                        coordinator.setResidentPaused(
                            id, paused,
                            if (paused) "Paused from Observer resident view." else "Resumed from Observer resident view.",
                        )
                    },
                )
            }
            item {
                ResidentSettingsCard(
                    state = rec.state,
                    selectedResidentId = ui.selectedResidentId,
                    actionFormat = ResidentActionFormat.fromStored(rec.meta.actionFormat),
                    updateVoice = ResidentUpdateVoice.fromStored(rec.meta.updateVoice),
                    activeTurn = ui.activeTurnId != null,
                    onSave = { id, name, prompts, presetId, body ->
                        coordinator.updateResidentConfig(id, prompts, presetId, body, name = name)
                    },
                    onAddResident = { name, prompts, presetId, body ->
                        coordinator.addResident(name, prompts, presetId, body)
                    },
                )
            }
            item { WatchSummaryCard(rec, ui) }
            item { WorldMapCard(rec.state, ui.selectedResidentId) }
            item { JournalsCard(ui.journals, rec.state) }
            item { DialogCard(rec.state.dialogue, rec.state) }
            item {
                Text(
                    "Turn records (observer only): chain of thought, tool call, and world result per round. " +
                        "New turns append below; reading position stays.",
                    fontWeight = FontWeight.SemiBold,
                    style = MaterialTheme.typography.titleSmall,
                )
            }
            if (visibleTurns.isEmpty()) {
                item { SectionCard("Turns", listOf("(none yet)")) }
            } else {
                // Chronological append below with stable keys keeps existing items in place, so a new
                // turn never shifts or jumps the observer's reading position.
                items(visibleTurns, key = { it.turnId }) { turn -> TurnCard(turn, rec.state) }
            }
            item { InterventionsCard(ui.interventions) }
            item {
                SectionCard(
                    "Public log",
                    rec.state.events.reversed().take(80).map { "${WorldClock.clockLabel(it.slot)} · ${it.text}" },
                )
            }
        }
    }

    val action = pending
    if (action != null) {
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text(action.label) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "A reason is required. It is stored with the intervention.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    OutlinedTextField(
                        value = reason,
                        onValueChange = { reason = it },
                        label = { Text("Reason") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = reason.isNotBlank(),
                    onClick = {
                        val r = reason
                        pending = null
                        when (action) {
                            ObserverAction.PAUSE -> coordinator.pause(r)
                            ObserverAction.STOP_TURN -> coordinator.stopTurn(r)
                            ObserverAction.STOP_SIMULATION -> coordinator.stopSimulation(r)
                            ObserverAction.RESUME -> coordinator.resume(r)
                        }
                    },
                ) { Text("Confirm") }
            },
            dismissButton = { TextButton(onClick = { pending = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun ObserverControlsCard(ui: WorldUiState, onAction: (ObserverAction) -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Welfare controls", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleMedium)
            val rec = ui.record
            if (rec == null) {
                Text("No world exists yet. Create one on the World tab.", style = MaterialTheme.typography.bodySmall)
                return@Column
            }
            val canResume = ui.paused || (ui.stopped && rec.meta.lastProcessedSlot >= 0L)
            Text(
                "Status: " + when {
                    ui.paused -> "paused"
                    ui.stopped -> "stopped"
                    else -> "running"
                } + (ui.activeTurnId?.let { " · active turn $it" } ?: " · no active turn"),
                style = MaterialTheme.typography.bodySmall,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { onAction(ObserverAction.PAUSE) },
                    enabled = !ui.stopped && !ui.paused,
                    modifier = Modifier.weight(1f),
                ) { Text("Pause") }
                OutlinedButton(
                    onClick = { onAction(ObserverAction.STOP_TURN) },
                    enabled = !ui.stopped,
                    modifier = Modifier.weight(1f),
                ) { Text("Stop turn") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { onAction(ObserverAction.STOP_SIMULATION) },
                    enabled = !ui.stopped,
                    modifier = Modifier.weight(1f),
                ) { Text("Stop simulation") }
                Button(
                    onClick = { onAction(ObserverAction.RESUME) },
                    enabled = canResume,
                    modifier = Modifier.weight(1f),
                ) { Text("Resume") }
            }
            Text(
                "Each control needs a reason and is logged with time, turn ID, and reason. " +
                    "Pause blocks the next turn; stop turn ends at the last valid action; stop simulation halts the clock and queue.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ResidentEditSelector(
    selectedId: String,
    labels: List<Pair<String, String>>,
    enabled: Boolean = true,
    onSelect: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Editing resident", style = MaterialTheme.typography.labelLarge)
        CompactFlow {
            for ((id, label) in labels) {
                if (id == selectedId) {
                    Button(onClick = { onSelect(id) }, enabled = enabled) { Text(label) }
                } else {
                    OutlinedButton(onClick = { onSelect(id) }, enabled = enabled) { Text(label) }
                }
            }
        }
        Text(
            "Each resident has its own name, prompt sections, section toggles, prompt preset, and body parameters. " +
                "Shared world parameters and the Energy/Hunger on/off switches are set once at world creation.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ResidentSettingsCard(
    state: WorldState,
    selectedResidentId: String?,
    actionFormat: ResidentActionFormat,
    updateVoice: ResidentUpdateVoice,
    activeTurn: Boolean,
    onSave: (String, String, PromptConfig, String, BodyRuleConfig) -> Unit,
    onAddResident: (String, PromptConfig, String, BodyRuleConfig) -> Unit,
) {
    val context = LocalContext.current
    var expanded by rememberSaveable(state.worldId) { mutableStateOf(false) }
    var adding by rememberSaveable(state.worldId) { mutableStateOf(false) }
    var editingId by rememberSaveable(state.worldId) {
        mutableStateOf(selectedResidentId ?: state.resident.id)
    }
    LaunchedEffect(selectedResidentId) {
        if (selectedResidentId != null && state.residentById(selectedResidentId) != null) editingId = selectedResidentId
    }
    val resident = state.residentById(editingId) ?: state.resident
    var residentName by remember(resident.id, resident.name) { mutableStateOf(resident.name) }
    var prompts by remember(resident.id, resident.prompts) { mutableStateOf(resident.prompts.normalized()) }
    var presetId by remember(resident.id, resident.promptPresetId) {
        mutableStateOf(resident.promptPresetId.ifBlank { "default" })
    }
    var body by remember(resident.id, resident.body) { mutableStateOf(resident.body) }
    var promptStatus by remember { mutableStateOf<String?>(null) }
    var bodyStatus by remember { mutableStateOf<String?>(null) }
    val dirty = residentName.trim() != resident.name.trim() ||
        prompts.normalized() != resident.prompts.normalized() ||
        presetId != resident.promptPresetId ||
        body != resident.body
    val presetSummary = state.allResidents().joinToString(" · ") { r ->
        val label = PromptPresets.ALL.firstOrNull { it.id == r.promptPresetId }?.label ?: r.promptPresetId
        "${r.name}: $label"
    }
    CreationSection(
        title = "Resident settings (prompts, preset, body)",
        subtitle = "View and edit each resident independently. Current presets: $presetSummary",
        expanded = expanded,
        onToggle = { expanded = !expanded },
    ) {
        ResidentEditSelector(
            selectedId = resident.id,
            labels = state.allResidents().map { it.id to "${it.name.ifBlank { it.id }} (${it.id})" },
            onSelect = {
                editingId = it
                promptStatus = null
                bodyStatus = null
            },
        )
        OutlinedTextField(
            value = residentName,
            onValueChange = { residentName = it.take(40) },
            label = { Text("Resident name") },
            singleLine = true,
            enabled = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            "Each resident has its own name, body, and prompt builder. Shared world parameters are set once at world creation.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedButton(
            onClick = { adding = !adding },
            enabled = true,
            modifier = Modifier.fillMaxWidth(),
        ) { Text(if (adding) "Close add resident" else "+ Add resident") }
        if (adding) {
            AddResidentBuilder(
                state = state,
                actionFormat = actionFormat,
                updateVoice = updateVoice,
                activeTurn = activeTurn,
                onAddResident = onAddResident,
            )
        }
        val displayName = residentName.trim().ifBlank { resident.id }
        Button(
            onClick = {
                onSave(resident.id, residentName.trim(), prompts.normalized(), presetId, body)
                promptStatus = "Saved $displayName's name, prompt, and body settings."
                bodyStatus = null
            },
            enabled = dirty && !activeTurn,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                when {
                    !dirty -> "All $displayName settings saved"
                    activeTurn -> "Wait for the current round to save $displayName's settings"
                    else -> "Save $displayName's name, prompt, and body settings"
                },
            )
        }
        if (dirty) {
            Text(
                if (activeTurn) {
                    "A round is running. Your edits stay on screen. Save them after the round ends so the turn does not overwrite them."
                } else {
                    "Unsaved changes for $displayName. Changes stay in this draft until you press save."
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (activeTurn) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            )
        }
        val draftState = remember(state, resident.id, residentName, prompts, presetId, body) {
            val base = state.perspective(resident.id)
            base.copy(
                resident = base.resident.copy(
                    name = residentName.trim(),
                    prompts = prompts.normalized(),
                    promptPresetId = presetId,
                    body = body,
                ),
                body = body,
                config = base.config.copy(prompts = prompts.normalized()),
            )
        }
        val promptData = remember(draftState, actionFormat, updateVoice) {
            runCatching {
                PromptPreviewData(
                    residentName = draftState.resident.name.trim(),
                    sectionDefaults = ResidentPrompts.promptSectionDefaults(draftState, actionFormat, updateVoice),
                    assembledPrompt = ResidentPrompts.buildSeedFrame(draftState, emptyList(), actionFormat, updateVoice).text,
                )
            }.getOrNull()
        } ?: PromptPreviewData(
            residentName = residentName.trim(),
            sectionDefaults = PromptSectionDefaults("", "", "", "", "", ""),
            assembledPrompt = "",
        )
        AdvancedPromptPanel(
            prompts = prompts,
            presetId = presetId,
            voice = updateVoice,
            residentName = promptData.residentName,
            sectionDefaults = promptData.sectionDefaults,
            assembledPrompt = promptData.assembledPrompt,
            enabled = true,
            status = promptStatus,
            onChange = {
                prompts = it.normalized()
                promptStatus = null
            },
            onApplyPreset = { preset: PromptPreset ->
                prompts = prompts.withPreset(preset).normalized()
                presetId = preset.id
                promptStatus = "Applied preset ${preset.label} to $displayName. Press save to apply it."
            },
            onSaveDefault = {
                PromptDefaultsStore.save(context, prompts)
                promptStatus = "Saved this prompt set as a default for new worlds."
            },
            onResetFactory = {
                prompts = PromptConfig()
                presetId = "default"
                promptStatus = "Reset $displayName's prompt fields to factory defaults. Press save to apply."
            },
        )
        BodyParametersPanel(
            body = body,
            energyEnabled = state.config.body.energyEnabled,
            hungerEnabled = state.config.body.hungerEnabled,
            enabled = true,
            defaultsStatus = bodyStatus,
            showSharedToggles = false,
            onBodyChange = {
                body = it
                bodyStatus = null
            },
            onTogglesChange = {},
            onSaveDefaults = {
                BodyDefaultsStore.save(context, body)
                bodyStatus = "Saved $displayName's body parameters as a default for new residents."
            },
            onResetDefaults = {
                body = BodyDefaultsStore.load(context)
                bodyStatus = "Loaded saved body defaults for $displayName. Press save to apply."
            },
            onReset = {
                body = BodyRuleConfig()
                bodyStatus = "Reset $displayName's body parameters to factory defaults. Press save to apply."
            },
        )
    }
}

/** Body and prompt builder for one new resident. Saved from the resident menu. */
@Composable
private fun AddResidentBuilder(
    state: WorldState,
    actionFormat: ResidentActionFormat,
    updateVoice: ResidentUpdateVoice,
    activeTurn: Boolean,
    onAddResident: (String, PromptConfig, String, BodyRuleConfig) -> Unit,
) {
    val context = LocalContext.current
    var newName by remember { mutableStateOf("") }
    var newPrompts by remember { mutableStateOf(PromptDefaultsStore.load(context).normalized()) }
    var newPresetId by remember { mutableStateOf("default") }
    var newBody by remember { mutableStateOf(BodyDefaultsStore.load(context)) }
    var addStatus by remember { mutableStateOf<String?>(null) }
    val cleanPrompts = newPrompts.normalized()
    val previewState = remember(state, newName, cleanPrompts, newPresetId, newBody) {
        state.copy(
            resident = state.resident.copy(
                name = newName.trim(),
                body = newBody,
                prompts = cleanPrompts,
                promptPresetId = newPresetId,
            ),
            body = newBody,
            config = state.config.copy(prompts = cleanPrompts),
        )
    }
    val promptData = remember(previewState, actionFormat, updateVoice) {
        runCatching {
            PromptPreviewData(
                residentName = previewState.resident.name.trim(),
                sectionDefaults = ResidentPrompts.promptSectionDefaults(previewState, actionFormat, updateVoice),
                assembledPrompt = ResidentPrompts.buildSeedFrame(previewState, emptyList(), actionFormat, updateVoice).text,
            )
        }.getOrNull()
    } ?: PromptPreviewData(
        residentName = newName.trim(),
        sectionDefaults = PromptSectionDefaults("", "", "", "", "", ""),
        assembledPrompt = "",
    )
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Add resident: body and prompt builder for this resident", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleSmall)
        OutlinedTextField(
            value = newName,
            onValueChange = { newName = it.take(40) },
            label = { Text("Name") },
            singleLine = true,
            enabled = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            "Leave the name blank to use a generated name. Each resident keeps its own name, body, and prompt builder.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        AdvancedPromptPanel(
            prompts = newPrompts,
            presetId = newPresetId,
            voice = updateVoice,
            residentName = promptData.residentName,
            sectionDefaults = promptData.sectionDefaults,
            assembledPrompt = promptData.assembledPrompt,
            enabled = true,
            status = addStatus,
            onChange = {
                newPrompts = it.normalized()
                addStatus = null
            },
            onApplyPreset = { preset: PromptPreset ->
                newPrompts = newPrompts.withPreset(preset).normalized()
                newPresetId = preset.id
                addStatus = "Applied preset ${preset.label} to the new resident."
            },
            onSaveDefault = {
                PromptDefaultsStore.save(context, newPrompts)
                addStatus = "Saved this prompt set as a default for new residents."
            },
            onResetFactory = {
                newPrompts = PromptConfig()
                newPresetId = "default"
                addStatus = "Reset the new resident's prompt fields to factory defaults."
            },
        )
        BodyParametersPanel(
            body = newBody,
            energyEnabled = state.config.body.energyEnabled,
            hungerEnabled = state.config.body.hungerEnabled,
            enabled = true,
            defaultsStatus = null,
            showSharedToggles = false,
            onBodyChange = {
                newBody = it
                addStatus = null
            },
            onTogglesChange = {},
            onSaveDefaults = {
                BodyDefaultsStore.save(context, newBody)
                addStatus = "Saved this body setup as a default for new residents."
            },
            onResetDefaults = {
                newBody = BodyDefaultsStore.load(context)
                addStatus = "Loaded saved body defaults for the new resident."
            },
            onReset = {
                newBody = BodyRuleConfig()
                addStatus = "Reset the new resident's body parameters to factory defaults."
            },
        )
        Button(
            onClick = {
                onAddResident(newName.trim(), newPrompts.normalized(), newPresetId, newBody)
                newName = ""
                addStatus = "Resident added. Edit the name, body, or prompt builder above at any time."
            },
            enabled = !activeTurn,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(if (activeTurn) "Wait for the current round to add a resident" else "Add this resident")
        }
        addStatus?.takeIf { it.isNotBlank() }?.let { status ->
            Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
private fun ResidentSwitcherCard(
    state: WorldState,
    selectedId: String?,
    onSelect: (String?) -> Unit,
    onTogglePause: (String, Boolean) -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Resident view", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (selectedId != null) {
                    OutlinedButton(onClick = { onSelect(null) }) { Text("Both") }
                } else {
                    Button(onClick = { onSelect(null) }) { Text("Both") }
                }
                for (resident in state.allResidents()) {
                    if (selectedId == resident.id) {
                        Button(onClick = { onSelect(resident.id) }) { Text(resident.name) }
                    } else {
                        OutlinedButton(onClick = { onSelect(resident.id) }) { Text(resident.name) }
                    }
                }
            }
            for (resident in state.allResidents()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        "${resident.name} (${resident.id}) · ${if (resident.paused) "paused" else "active"}",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedButton(onClick = { onTogglePause(resident.id, !resident.paused) }) {
                        Text(if (resident.paused) "Resume ${resident.name}" else "Pause ${resident.name}")
                    }
                }
            }
            Text(
                "Switch the viewed resident. Both journals and thoughts stay readable in the observer. Pause one resident; the other keeps acting.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun DialogCard(entries: List<com.gemmavillage.core.world.DialogEntry>, state: WorldState) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                "Dialog channel (observer only; separate from journals and turn history)",
                fontWeight = FontWeight.SemiBold,
                style = MaterialTheme.typography.titleSmall,
            )
            if (entries.isEmpty()) {
                Text("(none yet)", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                entries.reversed().take(80).forEach { entry ->
                    val from = state.residentById(entry.fromId)?.name ?: entry.fromId
                    val to = entry.toId?.let { state.residentById(it)?.name ?: it }.orEmpty()
                    Text(
                        "${entry.channel} · ${WorldClock.clockLabel(entry.slot)} · ${entry.kind} · $from" +
                            (if (to.isNotBlank()) " → $to" else "") + " · ${entry.minutes} min",
                        style = MaterialTheme.typography.labelMedium,
                    )
                    if (entry.text.isNotBlank()) Text(entry.text, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
private fun JournalsCard(entries: List<JournalEntry>, state: WorldState? = null) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                "Journals (observer only; private from other residents)",
                fontWeight = FontWeight.SemiBold,
                style = MaterialTheme.typography.titleSmall,
            )
            if (entries.isEmpty()) {
                Text("(none yet)", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                entries.reversed().forEach { entry ->
                    val name = state?.residentById(entry.residentId)?.name
                    Text(
                        "${if (name != null) "$name (${entry.residentId})" else entry.residentId} · Day ${entry.day} · ${WorldClock.clockLabel(entry.slot)}",
                        style = MaterialTheme.typography.labelMedium,
                    )
                    Text(entry.text, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
private fun TurnCard(turn: TurnRecord, state: WorldState? = null) {
    val timeFormat = remember { SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            val residentLabel = state?.residentById(turn.residentId)?.name?.let { "$it (${turn.residentId})" } ?: turn.residentId
            Text(
                "${WorldClock.clockLabel(turn.slot)} · $residentLabel · ${turn.kind.lowercase(Locale.US)} · ${turn.status}" +
                    (turn.endReason?.let { " ($it)" } ?: ""),
                fontWeight = FontWeight.SemiBold,
                style = MaterialTheme.typography.titleSmall,
            )
            Text(
                "${timeFormat.format(Date(turn.createdAtMs))} · ${turn.turnId}" +
                    (if (turn.durationMs > 0L) " · ${turn.durationMs} ms" else ""),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (turn.bodyStats.isNotBlank()) {
                Text("Body: ${turn.bodyStats}", style = MaterialTheme.typography.bodySmall)
            }
            if (turn.perceptionSummary.isNotBlank()) {
                Text("Perception: ${turn.perceptionSummary}", style = MaterialTheme.typography.bodySmall)
            }
            if (turn.promptTotalTokens > 0) {
                val layers = listOf("rules", "moment", "perception", "events", "journal")
                    .joinToString(" | ") { key -> "$key ${turn.promptLayerTokens[key] ?: 0}" }
                Text(
                    "Prompt tokens: $layers | total ${turn.promptTotalTokens} | thinking ${turn.thinkingTokens} | output ${turn.outputTokens}" +
                        (turn.finishReason?.let { " | finish $it" } ?: ""),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            val lines = RoundCardText.cardLines(
                thought = turn.thought,
                modelText = turn.modelText,
                calls = turn.calls.map { RoundCardText.CallView(it.tool, it.argsJson, it.applied, it.resultText) },
                endReason = turn.endReason,
                noActionReason = turn.noActionReason,
                warnings = turn.warnings,
            )
            if (lines.isEmpty()) {
                Text(
                    "(no model text recorded)",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                lines.forEach { line ->
                    val heading = line == RoundCardText.THOUGHT_HEADING || line == RoundCardText.MODEL_TEXT_HEADING
                    Text(
                        line,
                        style = if (heading) MaterialTheme.typography.labelMedium else MaterialTheme.typography.bodySmall,
                        fontWeight = if (line.startsWith("Action taken") || line.startsWith("No action")) FontWeight.Medium else null,
                    )
                }
            }
        }
    }
}

@Composable
private fun InterventionsCard(records: List<InterventionRecord>) {
    val timeFormat = remember { SimpleDateFormat("MMM d HH:mm", Locale.US) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Intervention log", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleSmall)
            if (records.isEmpty()) {
                Text("(none)", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                records.reversed().forEach { record ->
                    val label = when (record.kind) {
                        InterventionKind.PAUSE -> "PAUSE"
                        InterventionKind.RESUME -> "RESUME"
                        InterventionKind.STOP_TURN -> "STOP TURN"
                        InterventionKind.STOP_SIMULATION -> "STOP SIMULATION"
                        InterventionKind.CLOCK_RESUMED_AFTER_GAP -> "CLOCK RESUME AFTER GAP"
                        InterventionKind.SLOT_OVERRUN -> "SLOT OVERRUN"
                        InterventionKind.TURN_FAILED -> "TURN FAILED"
                    }
                    Text(
                        "${timeFormat.format(Date(record.atEpochMs))} · $label" +
                            " · Day ${record.day} ${String.format(Locale.US, "%02d:00", record.hour)}" +
                            (record.turnId?.let { " · turn $it" } ?: " · no turn"),
                        style = MaterialTheme.typography.labelMedium,
                    )
                    Text("Reason: ${record.reason}", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}
