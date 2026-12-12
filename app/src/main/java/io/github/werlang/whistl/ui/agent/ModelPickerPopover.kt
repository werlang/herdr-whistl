package io.github.werlang.whistl.ui.agent

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.werlang.whistl.R
import io.github.werlang.whistl.data.TerminalReach
import io.github.werlang.whistl.domain.DetectedModel
import io.github.werlang.whistl.domain.ModelCatalog
import io.github.werlang.whistl.domain.ModelNote
import io.github.werlang.whistl.domain.ModelSwitchCommand
import io.github.werlang.whistl.domain.ModelSwitchKind
import io.github.werlang.whistl.domain.ModelSwitchPhase
import io.github.werlang.whistl.ui.components.MinTouchTarget
import io.github.werlang.whistl.ui.theme.LocalWhistlTokens
import io.github.werlang.whistl.ui.theme.WhistlMono

/** The test tag of the model popover. */
const val AGENT_MODEL_POPOVER_TAG: String = "agent-model-popover"

/** The test tag of the model search field. */
const val AGENT_MODEL_SEARCH_TAG: String = "agent-model-search"

/** The test tag of the button that clears the model search. */
const val AGENT_MODEL_SEARCH_CLEAR_TAG: String = "agent-model-search-clear"

/** The test tag of the action that expands "Other model…". */
const val AGENT_MODEL_OTHER_TAG: String = "agent-model-other"

/** The test tag of the custom model id field. */
const val AGENT_MODEL_CUSTOM_FIELD_TAG: String = "agent-model-custom-field"

/** The test tag of the custom model submit button. */
const val AGENT_MODEL_CUSTOM_SWITCH_TAG: String = "agent-model-custom-switch"

/** The test tag of the footer action that opens the harness's own picker. */
const val AGENT_MODEL_NATIVE_TAG: String = "agent-model-native"

/** The test tag of the row for a curated model. */
fun modelOptionTag(id: String): String = "agent-model-option-$id" // i18n-ok: a test tag, not user-visible

/** The test tag of an effort row. */
fun modelEffortTag(level: String): String = "agent-model-effort-$level" // i18n-ok: a test tag, not user-visible

/** The test tag of the trigger beside Send. */
const val AGENT_MODEL_CHIP_TAG: String = "agent-model-chip"

private val PickerRowShape = RoundedCornerShape(8.dp)
private val ModelQueryWhitespace = Regex("\\s+") // i18n-ok: search token separator

@Composable
internal fun ModelPickerTrigger(
    state: AgentUiState,
    maxWidth: Dp,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val model = state.model
    val tokens = LocalWhistlTokens.current
    val fallback = stringResource(R.string.agent_model_chip)
    val label = modelLabel(model)
    val pending = model.phase is ModelSwitchPhase.Pending
    val text = if (pending) stringResource(R.string.agent_model_pending, label) else label
    val effort = model.displayEffort()
    val effortText = effort?.let { stringResource(effortLabelRes(it)) }
    val modelAndEffort = if (effortText == null) label else {
        stringResource(R.string.agent_model_chip_with_effort, label, effortText)
    }
    val disabledReason = when {
        model.canSwitch -> null
        state.reach == TerminalReach.Offline -> stringResource(R.string.agent_model_chip_description_offline)
        state.reach == TerminalReach.Gone || !state.live -> stringResource(R.string.agent_model_chip_description_finished)
        state.blockedAgent -> stringResource(R.string.agent_model_chip_description_blocked)
        else -> null
    }
    val description = when {
        disabledReason != null -> stringResource(R.string.agent_model_chip_description_disabled, modelAndEffort, disabledReason)
        pending -> stringResource(R.string.agent_model_chip_description_pending, modelAndEffort)
        label == fallback && effortText == null -> stringResource(R.string.agent_model_chip_description_unknown)
        else -> stringResource(R.string.agent_model_chip_description, modelAndEffort)
    }
    val nameStyle = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp, fontWeight = FontWeight.Medium)
    val effortStyle = MaterialTheme.typography.labelSmall.copy(fontSize = 11.5.sp)
    val measurer = rememberTextMeasurer()
    val compact = with(LocalDensity.current) {
        // Leave the field useful on narrow phones, where an ellipsis could swallow the whole model name.
        val controls = if (effortText == null) 56.dp else 60.dp
        val nameWidth = measurer.measure(text, style = nameStyle, maxLines = 1).size.width
        val effortWidth = effortText?.let { measurer.measure(it, style = effortStyle, maxLines = 1).size.width } ?: 0
        maxWidth < 152.dp && nameWidth + effortWidth + controls.roundToPx() > maxWidth.roundToPx()
    }
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    Box(
        modifier = modifier
            .height(MinTouchTarget)
            .widthIn(min = MinTouchTarget, max = maxWidth)
            .alpha(if (model.canSwitch) 1f else 0.38f)
            .clip(PickerRowShape)
            .clickable(
                enabled = model.canSwitch && !pending,
                interactionSource = interaction,
                role = Role.Button,
                onClick = onClick,
            )
            .testTag(AGENT_MODEL_CHIP_TAG)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier
                .height(28.dp)
                .background(
                    if (model.pickerOpen || hovered) MaterialTheme.colorScheme.surfaceVariant else tokens.field,
                    PickerRowShape,
                )
                .padding(horizontal = if (compact) 6.dp else 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (!compact) {
                Text(text, Modifier.weight(1f, fill = false), style = nameStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (effortText != null) Text(effortText, style = effortStyle, color = tokens.muted, maxLines = 1)
            }
            EffortGlyph(effort)
            Icon(Icons.Default.KeyboardArrowDown, contentDescription = null, tint = tokens.muted, modifier = Modifier.size(14.dp))
        }
    }
}

/** The screen places this surface above the composer, so the scroll viewport follows the usable window height. */
@Composable
internal fun ModelPickerPopover(
    model: AgentModelUiState,
    onSelectModel: (String) -> Unit,
    onSelectEffort: (String) -> Unit,
    onSearch: (String) -> Unit,
    onToggleCustom: () -> Unit,
    onCustomChange: (String) -> Unit,
    onSubmitCustom: () -> Unit,
    onNativePicker: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val catalog = model.catalog ?: return
    val title = stringResource(R.string.agent_model_title)
    val shape = RoundedCornerShape(12.dp)
    val currentId = currentModelId(model)
    val currentOption = currentId?.let(catalog::optionFor)
    val effort = model.displayEffort()
    val showSearch = catalog.models.size > ModelCatalog.SEARCH_THRESHOLD
    val query = if (showSearch) model.search.trim() else ""
    val terms = remember(query) { if (query.isEmpty()) emptyList() else query.split(ModelQueryWhitespace) }
    Surface(
        modifier = modifier.width(320.dp).heightIn(max = 420.dp)
            .testTag(AGENT_MODEL_POPOVER_TAG)
            .semantics { paneTitle = title },
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shadowElevation = 8.dp,
    ) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(6.dp)) {
            if (currentId != null && currentOption == null) PickerHeading(modelLabel(model))
            if (showSearch) ModelSearchField(text = model.search, onSearch = onSearch)
            var hasMatches = false
            for (group in catalog.modelGroups(currentId)) {
                var providerHeading = group.provider?.label
                for (option in group.models) {
                    val label = if (option.id == "default") stringResource(R.string.agent_model_note_default) else option.label
                    val note = option.note?.let { stringResource(modelNoteRes(it)) }
                    val fields = listOfNotNull(label, option.id, note, group.provider?.label, group.provider?.id) +
                        catalog.familyFor(option.id)?.variants.orEmpty().map { it.id }
                    if (terms.any { term -> fields.none { it.contains(term, ignoreCase = true) } }) continue
                    providerHeading?.let {
                        PickerHeading(it)
                        providerHeading = null
                    }
                    hasMatches = true
                    PickerRow(
                        label = label,
                        note = note,
                        current = currentOption?.id == option.id,
                        enabled = model.canSwitch,
                        tag = modelOptionTag(option.id),
                        onClick = { onSelectModel(option.id) },
                    )
                }
            }
            if (query.isNotEmpty() && !hasMatches) {
                Text(
                    stringResource(R.string.agent_model_search_empty, query),
                    Modifier.padding(10.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = LocalWhistlTokens.current.muted,
                )
            }
            if (query.isEmpty()) {
                PickerRow(
                    label = stringResource(R.string.agent_model_more),
                    note = stringResource(R.string.agent_model_native_note, catalog.harnessName, catalog.nativePickerCommand),
                    enabled = model.canSwitch,
                    tag = AGENT_MODEL_NATIVE_TAG,
                    onClick = onNativePicker,
                )
            }
            if (catalog.supportsEffort) {
                PickerHeading(stringResource(R.string.agent_model_effort))
                catalog.efforts.forEach { level ->
                    PickerRow(
                        label = stringResource(effortLabelRes(level)),
                        current = effort == level,
                        effort = level,
                        enabled = model.canSwitch,
                        tag = modelEffortTag(level),
                        onClick = { onSelectEffort(level) },
                    )
                }
            }
            if (query.isEmpty() && catalog.supportsCustomId) {
                CustomModelSection(model, model.canSwitch, onToggleCustom, onCustomChange, onSubmitCustom)
            }
        }
    }
}

@Composable
private fun PickerHeading(label: String) {
    Text(
        label,
        Modifier.padding(start = 10.dp, top = 6.dp, bottom = 2.dp).semantics { heading() },
        color = LocalWhistlTokens.current.muted,
        fontSize = 10.5.sp,
        fontWeight = FontWeight.SemiBold,
    )
}

@Composable
private fun PickerRow(
    label: String,
    enabled: Boolean,
    tag: String,
    onClick: () -> Unit,
    note: String? = null,
    current: Boolean = false,
    effort: String? = null,
) {
    val colors = MaterialTheme.colorScheme
    val tokens = LocalWhistlTokens.current
    val interaction = remember(tag) { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = MinTouchTarget)
            .clip(PickerRowShape)
            .background(if (hovered) colors.surfaceVariant else Color.Transparent)
            .clickable(enabled = enabled, interactionSource = interaction, role = Role.Button, onClick = onClick)
            .testTag(tag)
            .semantics { if (current) selected = true }
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (effort != null) EffortGlyph(effort)
        Column(Modifier.weight(1f)) {
            Text(
                label,
                color = if (current) colors.primary else colors.onSurface,
                fontSize = 12.5.sp,
                lineHeight = 16.sp,
                fontWeight = FontWeight.Medium,
            )
            if (note != null) Text(note, color = tokens.muted, fontSize = 11.sp, lineHeight = 14.sp)
        }
        if (current) Icon(Icons.Default.Check, contentDescription = null, tint = colors.primary, modifier = Modifier.size(14.dp))
    }
}

@Composable
private fun EffortGlyph(effort: String?) {
    val filled = when (effort?.lowercase()) {
        "minimal", "low" -> 1
        "medium" -> 2
        "high" -> 3
        "xhigh" -> 4
        "max", "ultra" -> 5
        else -> 0
    }
    val active = MaterialTheme.colorScheme.primary
    val inactive = LocalWhistlTokens.current.muted.copy(alpha = 0.35f)
    Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.Bottom) {
        repeat(5) { index ->
            Spacer(
                Modifier.size(2.dp, (3 + 2 * index).dp)
                    .background(if (index < filled) active else inactive, RoundedCornerShape(1.dp)),
            )
        }
    }
}

@Composable
private fun modelLabel(model: AgentModelUiState): String {
    val label = when (val phase = model.phase) {
        is ModelSwitchPhase.Pending -> phase.targetLabel
        else -> model.currentDetection()?.label
    }
    return label?.takeIf { it.isNotBlank() } ?: stringResource(R.string.agent_model_chip)
}

private fun AgentModelUiState.displayEffort(): String? =
    (phase as? ModelSwitchPhase.Pending)?.targetEffort ?: effort ?: currentDetection()?.effort

private fun AgentModelUiState.currentDetection(): DetectedModel? =
    detected ?: chosen ?: (phase as? ModelSwitchPhase.Confirmed)?.detected


/** The search field, shown only for a catalog larger than [ModelCatalog.SEARCH_THRESHOLD]. */
@Composable
private fun ModelSearchField(text: String, onSearch: (String) -> Unit) {
    val tokens = LocalWhistlTokens.current
    val label = stringResource(R.string.agent_model_search)
    val clear = stringResource(R.string.agent_model_search_clear)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = MinTouchTarget)
            .background(tokens.field, RoundedCornerShape(10.dp))
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(10.dp))
            .padding(start = 12.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = Icons.Default.Search,
            contentDescription = null,
            tint = tokens.muted,
            modifier = Modifier.size(18.dp),
        )
        BasicTextField(
            value = text,
            onValueChange = onSearch,
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyMedium.copy(
                fontFamily = WhistlMono,
                color = MaterialTheme.colorScheme.onSurface,
            ),
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            modifier = Modifier
                .weight(1f)
                .testTag(AGENT_MODEL_SEARCH_TAG),
            decorationBox = { inner ->
                Box(contentAlignment = Alignment.CenterStart) {
                    if (text.isEmpty()) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.bodyMedium,
                            color = tokens.muted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    inner()
                }
            },
        )
        if (text.isNotEmpty()) {
            IconButton(
                onClick = { onSearch("") },
                modifier = Modifier
                    .size(MinTouchTarget)
                    .testTag(AGENT_MODEL_SEARCH_CLEAR_TAG),
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = clear,
                    tint = tokens.muted,
                )
            }
        } else {
            Spacer(Modifier.width(8.dp))
        }
    }
}

/** "Other model…": an expandable id field with a 48 dp Switch button. */
@Composable
private fun CustomModelSection(
    model: AgentModelUiState,
    enabled: Boolean,
    onToggle: () -> Unit,
    onChange: (String) -> Unit,
    onSubmit: () -> Unit,
) {
    val tokens = LocalWhistlTokens.current
    if (!model.customOpen) {
        PickerRow(
            label = stringResource(R.string.agent_model_other),
            enabled = enabled,
            tag = AGENT_MODEL_OTHER_TAG,
            onClick = onToggle,
        )
        return
    }
    val id = ModelSwitchCommand.sanitizeModelId(model.customId)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            BasicTextField(
                value = model.customId,
                onValueChange = onChange,
                singleLine = true,
                enabled = enabled,
                textStyle = MaterialTheme.typography.bodyMedium.copy(
                    fontFamily = WhistlMono,
                    color = MaterialTheme.colorScheme.onSurface,
                ),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = MinTouchTarget)
                    .testTag(AGENT_MODEL_CUSTOM_FIELD_TAG)
                    .background(tokens.field, RoundedCornerShape(10.dp))
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(10.dp))
                    .padding(horizontal = 12.dp),
                decorationBox = { inner ->
                    Box(contentAlignment = Alignment.CenterStart) {
                        if (model.customId.isEmpty()) {
                            Text(
                                text = stringResource(R.string.agent_model_custom_label),
                                style = MaterialTheme.typography.bodyMedium,
                                fontFamily = WhistlMono,
                                color = tokens.muted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        inner()
                    }
                },
            )
            TextButton(
                onClick = onSubmit,
                enabled = enabled && id != null,
                modifier = Modifier
                    .heightIn(min = MinTouchTarget)
                    .testTag(AGENT_MODEL_CUSTOM_SWITCH_TAG),
            ) {
                Text(stringResource(R.string.agent_model_custom_switch))
            }
        }
        if (model.customId.isNotBlank() && id == null) {
            Text(
                text = stringResource(R.string.agent_model_custom_invalid),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

/** The model id the popover marks as current, or `null` when the screen has not named one. */
private fun currentModelId(model: AgentModelUiState): String? = when (val phase = model.phase) {
    is ModelSwitchPhase.Pending -> phase.targetId.takeIf { phase.kind != ModelSwitchKind.NativePicker }
    else -> model.currentDetection()?.id
}

/** The localized note for a curated model. */
fun modelNoteRes(note: ModelNote): Int = when (note) {
    ModelNote.Default -> R.string.agent_model_note_default
    ModelNote.Balanced -> R.string.agent_model_note_balanced
    ModelNote.DeepReasoning -> R.string.agent_model_note_deep_reasoning
    ModelNote.Fastest -> R.string.agent_model_note_fastest
    ModelNote.PlanWithOpus -> R.string.agent_model_note_plan_with_opus
    ModelNote.Flagship -> R.string.agent_model_note_flagship
    ModelNote.Coding -> R.string.agent_model_note_coding
    ModelNote.Compact -> R.string.agent_model_note_compact
}

/** The localized name of an effort level, using Medium for an unexpected level. */
fun effortLabelRes(level: String): Int = when (level) {
    "low" -> R.string.agent_model_effort_low
    "medium" -> R.string.agent_model_effort_medium
    "high" -> R.string.agent_model_effort_high
    "max" -> R.string.agent_model_effort_max
    else -> R.string.agent_model_effort_medium
}
