package io.github.werlang.whistl.ui.agent

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.werlang.whistl.R
import io.github.werlang.whistl.domain.ModelCatalog
import io.github.werlang.whistl.domain.ModelNote
import io.github.werlang.whistl.domain.ModelOption
import io.github.werlang.whistl.domain.ModelSwitchCommand
import io.github.werlang.whistl.domain.ModelSwitchKind
import io.github.werlang.whistl.domain.ModelSwitchPhase
import io.github.werlang.whistl.ui.components.MinTouchTarget
import io.github.werlang.whistl.ui.components.SheetDragHandle
import io.github.werlang.whistl.ui.theme.LocalWhistlTokens
import io.github.werlang.whistl.ui.theme.WhistlMono

/** The test tag of the model picker sheet. */
const val AGENT_MODEL_SHEET_TAG: String = "agent-model-sheet"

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

/** The test tag of an effort chip. */
fun modelEffortTag(level: String): String = "agent-model-effort-$level" // i18n-ok: a test tag, not user-visible

/** The top corner radius of every bottom sheet (SPEC §3). */
private val SHEET_TOP_RADIUS = 22.dp

/**
 * The model picker (SPEC §2.5): the harness's curated models, an optional effort row, an optional custom id and
 * the harness's own picker. Every row and chip is at least a 48 dp touch target, and the model ids and commands
 * are monospace.
 *
 * @param model the switcher's state.
 * @param onDismiss called when the sheet is dismissed.
 * @param onSelectModel called with a curated row's base id.
 * @param onSelectEffort called with an effort level.
 * @param onSearch called with the search text.
 * @param onToggleCustom expands or collapses the custom id field.
 * @param onCustomChange called with the custom id text.
 * @param onSubmitCustom sends the custom id.
 * @param onNativePicker sends the harness's own picker command.
 * @param modifier the modifier for the sheet.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelPickerSheet(
    model: AgentModelUiState,
    onDismiss: () -> Unit,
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
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        modifier = modifier.testTag(AGENT_MODEL_SHEET_TAG),
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = SHEET_TOP_RADIUS, topEnd = SHEET_TOP_RADIUS),
        containerColor = MaterialTheme.colorScheme.surface,
        dragHandle = { SheetDragHandle() },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 620.dp)
                .verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SheetHeader(catalog)
            if (catalog.models.size > ModelCatalog.SEARCH_THRESHOLD) {
                ModelSearchField(
                    text = model.search,
                    onSearch = onSearch,
                )
            }
            if (catalog.supportsEffort) {
                EffortSection(
                    catalog = catalog,
                    selected = model.effort,
                    enabled = model.canSwitch,
                    onSelect = onSelectEffort,
                )
            }
            val query = model.search.trim()
            val shown = if (query.isEmpty()) {
                catalog.models
            } else {
                catalog.models.filter {
                    it.label.contains(query, ignoreCase = true) || it.id.contains(query, ignoreCase = true)
                }
            }
            val current = currentModelId(model)
            shown.forEach { option ->
                ModelRow(
                    option = option,
                    current = current != null && catalog.optionFor(current)?.id == option.id,
                    enabled = model.canSwitch,
                    onClick = { onSelectModel(option.id) },
                )
            }
            if (catalog.supportsCustomId) {
                CustomModelSection(
                    model = model,
                    enabled = model.canSwitch,
                    onToggle = onToggleCustom,
                    onChange = onCustomChange,
                    onSubmit = onSubmitCustom,
                )
            }
            HorizontalDivider(thickness = 1.dp, color = MaterialTheme.colorScheme.outlineVariant)
            NativePickerRow(
                command = catalog.nativePickerCommand,
                enabled = model.canSwitch,
                onClick = onNativePicker,
            )
            Spacer(Modifier.size(4.dp))
        }
    }
}

/** The sheet's title and the harness it switches. */
@Composable
private fun SheetHeader(catalog: ModelCatalog) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = stringResource(R.string.agent_model_title),
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.semantics { heading() },
        )
        Text(
            text = catalog.harnessName,
            style = MaterialTheme.typography.labelLarge,
            color = LocalWhistlTokens.current.muted,
        )
    }
}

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

/** The effort row: one chip per level, accented and checked on the selected one. */
@Composable
private fun EffortSection(
    catalog: ModelCatalog,
    selected: String?,
    enabled: Boolean,
    onSelect: (String) -> Unit,
) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = stringResource(R.string.agent_model_effort),
            style = MaterialTheme.typography.labelLarge,
            color = LocalWhistlTokens.current.muted,
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            catalog.efforts.forEach { level ->
                EffortChip(
                    label = stringResource(effortLabelRes(level)),
                    selected = selected == level,
                    enabled = enabled,
                    tag = modelEffortTag(level),
                    onClick = { onSelect(level) },
                )
            }
        }
    }
}

/** One effort chip: 48 dp tall, accent when selected, with a check inside. */
@Composable
private fun EffortChip(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    tag: String,
    onClick: () -> Unit,
) {
    val tokens = LocalWhistlTokens.current
    val colours = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(50)
    Row(
        modifier = Modifier
            .heightIn(min = MinTouchTarget)
            .widthIn(min = MinTouchTarget)
            .testTag(tag)
            .background(if (selected) colours.primary else tokens.field, shape)
            .border(
                BorderStroke(1.dp, if (selected) colours.primary else colours.outlineVariant),
                shape,
            )
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (selected) {
            Icon(
                imageVector = Icons.Default.Check,
                contentDescription = null,
                tint = colours.onPrimary,
                modifier = Modifier.size(16.dp),
            )
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = if (selected) colours.onPrimary else colours.onSurface,
        )
    }
}

/** One curated model: title, the localized note and the plain id, with a check on the current row. */
@Composable
private fun ModelRow(
    option: ModelOption,
    current: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val tokens = LocalWhistlTokens.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = MinTouchTarget)
            .testTag(modelOptionTag(option.id))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { if (current) selected = true }
            .padding(vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                // The "default" row is a generic choice, so its title is localized ("Padrão" in pt-BR).
                text = if (option.id == "default") {
                    stringResource(R.string.agent_model_note_default)
                } else {
                    option.label
                },
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = if (current) FontWeight.SemiBold else FontWeight.Normal,
                color = if (enabled) MaterialTheme.colorScheme.onSurface else tokens.muted,
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                option.note?.let { note ->
                    Text(
                        text = stringResource(modelNoteRes(note)),
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.muted,
                    )
                }
                Text(
                    text = option.id,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = WhistlMono,
                    color = tokens.dim,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (current) {
            Icon(
                imageVector = Icons.Default.Check,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp),
            )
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
        TextButton(
            onClick = onToggle,
            enabled = enabled,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = MinTouchTarget)
                .testTag(AGENT_MODEL_OTHER_TAG),
        ) {
            Text(
                text = stringResource(R.string.agent_model_other),
                modifier = Modifier.fillMaxWidth(),
                textAlign = TextAlign.Start,
            )
        }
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

/** "More models…": sends the harness's own picker and shows its command in monospace. */
@Composable
private fun NativePickerRow(command: String, enabled: Boolean, onClick: () -> Unit) {
    val tokens = LocalWhistlTokens.current
    TextButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = MinTouchTarget)
            .testTag(AGENT_MODEL_NATIVE_TAG),
    ) {
        Text(
            text = stringResource(R.string.agent_model_more),
            modifier = Modifier.weight(1f),
            textAlign = TextAlign.Start,
        )
        Text(
            text = command,
            style = MaterialTheme.typography.bodySmall,
            fontFamily = WhistlMono,
            color = tokens.dim,
        )
    }
}

/** The model id the sheet marks as current, or `null` when the screen has not named one. */
internal fun currentModelId(model: AgentModelUiState): String? = when (val phase = model.phase) {
    is ModelSwitchPhase.Confirmed -> phase.detected.id
    is ModelSwitchPhase.Pending -> phase.targetId.takeIf { phase.kind != ModelSwitchKind.NativePicker }
    else -> model.detected?.id ?: model.chosen?.id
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

/** The localized name of an effort level, falling back to the level itself for a level this build adds later. */
fun effortLabelRes(level: String): Int = when (level) {
    "low" -> R.string.agent_model_effort_low
    "medium" -> R.string.agent_model_effort_medium
    "high" -> R.string.agent_model_effort_high
    "max" -> R.string.agent_model_effort_max
    else -> R.string.agent_model_effort_medium
}
