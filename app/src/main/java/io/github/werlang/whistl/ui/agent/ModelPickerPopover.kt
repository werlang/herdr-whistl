package io.github.werlang.whistl.ui.agent

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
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
import androidx.compose.ui.draw.shadow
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.werlang.whistl.R
import io.github.werlang.whistl.data.TerminalReach
import io.github.werlang.whistl.domain.DetectedModel
import io.github.werlang.whistl.domain.ModelCatalog
import io.github.werlang.whistl.domain.ModelSwitchCommand
import io.github.werlang.whistl.domain.ModelSwitchPhase
import io.github.werlang.whistl.ui.components.MinTouchTarget
import io.github.werlang.whistl.ui.theme.LocalWhistlTokens
import io.github.werlang.whistl.ui.theme.WhistlLightSurface
import io.github.werlang.whistl.ui.theme.WhistlMono

/** The test tag of the model popover. */
const val AGENT_MODEL_POPOVER_TAG: String = "agent-model-popover"

/** The test tag of the effort-slider screen inside the popover. */
const val AGENT_MODEL_EFFORT_VIEW_TAG: String = "agent-model-effort-view"

/** The test tag of the searchable model-list screen inside the popover. */
const val AGENT_MODEL_LIST_VIEW_TAG: String = "agent-model-list-view"

/** The test tag of the model row on the effort screen that opens the model list. */
const val AGENT_MODEL_CHANGE_ROW_TAG: String = "agent-model-change-row"

/** The test tag of the back button on the model list screen. */
const val AGENT_MODEL_BACK_TAG: String = "agent-model-back"

/** The test tag of the Material 3 effort slider. */
const val AGENT_MODEL_EFFORT_SLIDER_TAG: String = "agent-model-effort-slider"

/** The test tag of the effort slider's custom thumb target. */
const val AGENT_MODEL_EFFORT_THUMB_TAG: String = "agent-model-effort-thumb"

/** The test tag of the active/previewed effort text label. */
const val AGENT_MODEL_EFFORT_VALUE_TAG: String = "agent-model-effort-value"

/** The test tag of the staged-model confirmation banner. */
const val AGENT_MODEL_STAGED_BANNER_TAG: String = "agent-model-staged-banner"

/** The test tag of the staged-model Apply action. */
const val AGENT_MODEL_STAGED_APPLY_TAG: String = "agent-model-staged-apply"

/** The test tag of the staged-model Cancel action. */
const val AGENT_MODEL_STAGED_CANCEL_TAG: String = "agent-model-staged-cancel"

/** The test tag of the loading status message when discovery is in flight. */
const val AGENT_MODEL_LOADING_TAG: String = "agent-model-loading"

/** The test tag of the honest empty state when a harness did not report models. */
const val AGENT_MODEL_UNAVAILABLE_TAG: String = "agent-model-unavailable"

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

/** The test tag of the row for a discovered model. */
fun modelOptionTag(id: String): String = "agent-model-option-$id" // i18n-ok: a test tag, not user-visible

/** The test tag of an effort stop label. */
fun modelEffortTag(level: String): String = "agent-model-effort-$level" // i18n-ok: a test tag, not user-visible

/** The test tag of the compact chip trigger. */
const val AGENT_MODEL_CHIP_TAG: String = "agent-model-chip"

private val PickerRowShape = RoundedCornerShape(8.dp)
private val ModelQueryWhitespace = Regex("\\s+") // i18n-ok: search token separator
private val SliderThumbVisualSize = 30.dp
private const val INLINE_STOP_LABEL_LIMIT = 6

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
    val effort = model.activeEffort()
    val effortText = effort?.let { effortDisplayLabel(it) }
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

/**
 * Two-screen model & effort popover anchored below the Agent header (SPEC §2.5):
 * opens on the discrete effort slider when the active model exposes effort levels, and opens directly on the
 * searchable model list when no effort levels are available.
 */
@Composable
internal fun ModelPickerPopover(
    model: AgentModelUiState,
    onOpenModelList: () -> Unit,
    onBackToEffort: () -> Unit,
    onEffortDrag: (Float) -> Unit,
    onEffortRelease: () -> Unit,
    onSelectEffortStop: (Int) -> Unit,
    onApplyStagedModel: () -> Unit,
    onCancelStagedModel: () -> Unit,
    onSelectModel: (String) -> Unit,
    onSearch: (String) -> Unit,
    onToggleCustom: () -> Unit,
    onCustomChange: (String) -> Unit,
    onSubmitCustom: () -> Unit,
    onNativePicker: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val catalog = model.catalog ?: return
    val title = stringResource(R.string.agent_model_title)
    val shape = RoundedCornerShape(14.dp)
    val stops = model.effortStops()
    val showList = model.listOpen || stops.isEmpty()

    Surface(
        modifier = modifier
            .width(320.dp)
            .heightIn(max = 420.dp)
            .testTag(AGENT_MODEL_POPOVER_TAG)
            .semantics { paneTitle = title },
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shadowElevation = 8.dp,
    ) {
        if (!showList) {
            EffortScreen(
                model = model,
                catalog = catalog,
                stops = stops,
                onOpenModelList = onOpenModelList,
                onEffortDrag = onEffortDrag,
                onEffortRelease = onEffortRelease,
                onSelectEffortStop = onSelectEffortStop,
                onApplyStagedModel = onApplyStagedModel,
                onCancelStagedModel = onCancelStagedModel,
            )
        } else {
            ModelListScreen(
                model = model,
                catalog = catalog,
                canGoBack = stops.isNotEmpty(),
                onBackToEffort = onBackToEffort,
                onSelectModel = onSelectModel,
                onSearch = onSearch,
                onToggleCustom = onToggleCustom,
                onCustomChange = onCustomChange,
                onSubmitCustom = onSubmitCustom,
                onNativePicker = onNativePicker,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EffortScreen(
    model: AgentModelUiState,
    catalog: ModelCatalog,
    stops: List<String>,
    onOpenModelList: () -> Unit,
    onEffortDrag: (Float) -> Unit,
    onEffortRelease: () -> Unit,
    onSelectEffortStop: (Int) -> Unit,
    onApplyStagedModel: () -> Unit,
    onCancelStagedModel: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val tokens = LocalWhistlTokens.current
    val staged = model.stagedModel
    val activeModelLabel = staged?.label ?: modelLabel(model)
    val providerLabel = staged?.provider
        ?: model.committedModelId()?.let(catalog::optionFor)?.provider?.label
        ?: catalog.harnessName
    val previewIndex = model.previewEffortIndex().coerceIn(0, (stops.size - 1).coerceAtLeast(0))
    val previewEffort = stops.getOrNull(previewIndex)
    val previewLabel = previewEffort?.let { effortDisplayLabel(it) }.orEmpty()
    val sliderDescription = stringResource(R.string.agent_model_effort_slider_description, previewLabel)
    val interaction = remember { MutableInteractionSource() }
    val rowHovered by interaction.collectIsHoveredAsState()

    Column(
        modifier = Modifier
            .verticalScroll(rememberScrollState())
            .padding(8.dp)
            .testTag(AGENT_MODEL_EFFORT_VIEW_TAG),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // Header row: active or staged model name + provider, tapping opens the searchable model list.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = MinTouchTarget)
                .clip(PickerRowShape)
                .background(if (rowHovered) colors.surfaceVariant else Color.Transparent)
                .clickable(
                    enabled = model.canSwitch,
                    interactionSource = interaction,
                    role = Role.Button,
                    onClick = onOpenModelList,
                )
                .testTag(AGENT_MODEL_CHANGE_ROW_TAG)
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = activeModelLabel,
                    color = colors.onSurface,
                    fontSize = 13.sp,
                    lineHeight = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = providerLabel,
                    color = tokens.muted,
                    fontSize = 11.sp,
                    lineHeight = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = stringResource(R.string.agent_model_models_button),
                color = tokens.muted,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Medium,
            )
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = tokens.muted,
                modifier = Modifier.size(16.dp),
            )
        }

        if (staged != null) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(PickerRowShape)
                    .background(colors.primary.copy(alpha = 0.10f))
                    .padding(horizontal = 10.dp, vertical = 8.dp)
                    .testTag(AGENT_MODEL_STAGED_BANNER_TAG),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = stringResource(R.string.agent_model_staged_hint, staged.label),
                    color = colors.primary,
                    fontSize = 11.5.sp,
                    lineHeight = 15.sp,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        onClick = onCancelStagedModel,
                        modifier = Modifier
                            .heightIn(min = MinTouchTarget)
                            .widthIn(min = MinTouchTarget)
                            .testTag(AGENT_MODEL_STAGED_CANCEL_TAG),
                    ) {
                        Text(
                            text = stringResource(R.string.agent_model_staged_cancel),
                            color = tokens.muted,
                        )
                    }
                    TextButton(
                        onClick = onApplyStagedModel,
                        enabled = model.canSwitch,
                        modifier = Modifier
                            .heightIn(min = MinTouchTarget)
                            .widthIn(min = MinTouchTarget)
                            .testTag(AGENT_MODEL_STAGED_APPLY_TAG),
                    ) {
                        Text(text = stringResource(R.string.agent_model_staged_apply))
                    }
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.agent_model_effort),
                    color = tokens.muted,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.semantics { heading() },
                )
                if (previewEffort != null) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        EffortGlyph(previewEffort)
                        Text(
                            text = previewLabel,
                            color = colors.primary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.testTag(AGENT_MODEL_EFFORT_VALUE_TAG),
                        )
                    }
                }
            }

            val sliderColors = SliderDefaults.colors(
                thumbColor = WhistlLightSurface,
                activeTrackColor = colors.primary,
                inactiveTrackColor = tokens.muted.copy(alpha = 0.28f),
                activeTickColor = colors.onPrimary.copy(alpha = 0.55f),
                inactiveTickColor = tokens.muted.copy(alpha = 0.55f),
            )
            Slider(
                value = model.effortSliderValue.coerceIn(0f, 100f),
                onValueChange = onEffortDrag,
                onValueChangeFinished = onEffortRelease,
                valueRange = 0f..100f,
                steps = (stops.size - 2).coerceAtLeast(0),
                enabled = model.canSwitch && stops.size > 1,
                colors = sliderColors,
                thumb = {
                    Box(
                        modifier = Modifier
                            .size(MinTouchTarget)
                            .testTag(AGENT_MODEL_EFFORT_THUMB_TAG),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(SliderThumbVisualSize)
                                .shadow(elevation = 3.dp, shape = CircleShape)
                                .clip(CircleShape)
                                .background(WhistlLightSurface)
                                .border(2.5.dp, colors.primary, CircleShape),
                        )
                    }
                },
                track = { sliderState ->
                    SliderDefaults.Track(
                        sliderState = sliderState,
                        colors = sliderColors,
                        modifier = Modifier.height(8.dp),
                    )
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = MinTouchTarget)
                    .testTag(AGENT_MODEL_EFFORT_SLIDER_TAG)
                    .semantics { contentDescription = sliderDescription },
            )

            EffortStopLabels(
                stops = stops,
                activeIndex = previewIndex,
                enabled = model.canSwitch,
                onSelectStop = onSelectEffortStop,
            )

            Text(
                text = stringResource(
                    when {
                        model.effortDragging -> R.string.agent_model_effort_hint_dragging
                        staged != null -> R.string.agent_model_effort_hint_staged
                        else -> R.string.agent_model_effort_hint
                    },
                ),
                color = tokens.muted,
                fontSize = 10.5.sp,
                lineHeight = 14.sp,
            )
        }
    }
}

@Composable
private fun EffortStopLabels(
    stops: List<String>,
    activeIndex: Int,
    enabled: Boolean,
    onSelectStop: (Int) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val tokens = LocalWhistlTokens.current
    val scrollable = stops.size > INLINE_STOP_LABEL_LIMIT
    Row(
        modifier = if (scrollable) {
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
        } else {
            Modifier.fillMaxWidth()
        },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        stops.forEachIndexed { index, level ->
            val selectedStop = index == activeIndex
            val stopLabel = effortDisplayLabel(level)
            val alignment = when {
                scrollable -> Alignment.Center
                index == 0 -> Alignment.CenterStart
                index == stops.lastIndex -> Alignment.CenterEnd
                else -> Alignment.Center
            }
            val textAlign = when {
                scrollable -> TextAlign.Center
                index == 0 -> TextAlign.Start
                index == stops.lastIndex -> TextAlign.End
                else -> TextAlign.Center
            }
            Box(
                modifier = (if (scrollable) Modifier.widthIn(min = MinTouchTarget) else Modifier.weight(1f))
                    .heightIn(min = MinTouchTarget)
                    .widthIn(min = MinTouchTarget)
                    .clip(PickerRowShape)
                    .clickable(enabled = enabled, role = Role.Button) { onSelectStop(index) }
                    .testTag(modelEffortTag(level))
                    .semantics { if (selectedStop) selected = true }
                    .padding(horizontal = 2.dp),
                contentAlignment = alignment,
            ) {
                Text(
                    text = stopLabel,
                    color = if (selectedStop) colors.primary else tokens.muted,
                    fontSize = 10.5.sp,
                    fontWeight = if (selectedStop) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = textAlign,
                )
            }
        }
    }
}

@Composable
private fun ModelListScreen(
    model: AgentModelUiState,
    catalog: ModelCatalog,
    canGoBack: Boolean,
    onBackToEffort: () -> Unit,
    onSelectModel: (String) -> Unit,
    onSearch: (String) -> Unit,
    onToggleCustom: () -> Unit,
    onCustomChange: (String) -> Unit,
    onSubmitCustom: () -> Unit,
    onNativePicker: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val tokens = LocalWhistlTokens.current
    val currentId = model.committedModelId()
    val currentOption = currentId?.let(catalog::optionFor)
    val showSearch = catalog.models.size > ModelCatalog.SEARCH_THRESHOLD
    val query = if (showSearch) model.search.trim() else ""
    val terms = remember(query) { if (query.isEmpty()) emptyList() else query.split(ModelQueryWhitespace) }

    Column(
        modifier = Modifier
            .verticalScroll(rememberScrollState())
            .padding(6.dp)
            .testTag(AGENT_MODEL_LIST_VIEW_TAG),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (canGoBack) {
                Row(
                    modifier = Modifier
                        .heightIn(min = MinTouchTarget)
                        .widthIn(min = MinTouchTarget)
                        .clip(PickerRowShape)
                        .clickable(role = Role.Button, onClick = onBackToEffort)
                        .testTag(AGENT_MODEL_BACK_TAG)
                        .padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = null,
                        tint = tokens.muted,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = stringResource(R.string.agent_model_back),
                        color = tokens.muted,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
            Text(
                text = stringResource(R.string.agent_model_models_button),
                color = colors.onSurface,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .padding(horizontal = 6.dp, vertical = 6.dp)
                    .semantics { heading() },
            )
        }

        if (currentId != null && currentOption == null) PickerHeading(modelLabel(model))
        if (showSearch) ModelSearchField(text = model.search, onSearch = onSearch)

        if (catalog.models.isEmpty()) {
            val statusText = if (model.catalogState == ModelCatalogState.Loading) {
                stringResource(R.string.agent_model_loading)
            } else {
                stringResource(R.string.agent_model_unavailable)
            }
            val statusTag = if (model.catalogState == ModelCatalogState.Loading) {
                AGENT_MODEL_LOADING_TAG
            } else {
                AGENT_MODEL_UNAVAILABLE_TAG
            }
            Text(
                text = statusText,
                color = tokens.muted,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier
                    .padding(horizontal = 10.dp, vertical = 10.dp)
                    .testTag(statusTag),
            )
        } else {
            var hasMatches = false
            for (group in catalog.modelGroups(currentId)) {
                var providerHeading = group.provider?.label
                for (option in group.models) {
                    val note = option.description
                    val fields = listOfNotNull(
                        option.label,
                        option.id,
                        option.resolvedId,
                        note,
                        group.provider?.label,
                        group.provider?.id,
                    ) + option.aliases + catalog.familyFor(option.id)?.variants.orEmpty().map { it.id }
                    if (terms.any { term -> fields.none { it.contains(term, ignoreCase = true) } }) continue
                    providerHeading?.let {
                        PickerHeading(it)
                        providerHeading = null
                    }
                    hasMatches = true
                    PickerRow(
                        label = option.label,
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
                    color = tokens.muted,
                )
            }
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
        if (query.isEmpty() && catalog.supportsCustomId) {
            CustomModelSection(model, model.canSwitch, onToggleCustom, onCustomChange, onSubmitCustom)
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
) {
    val colors = MaterialTheme.colorScheme
    val tokens = LocalWhistlTokens.current
    val interaction = remember(tag) { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = MinTouchTarget)
            .clip(PickerRowShape)
            .background(if (hovered) colors.surfaceVariant else Color.Transparent)
            .clickable(enabled = enabled, interactionSource = interaction, role = Role.Button, onClick = onClick)
            .testTag(tag)
            .semantics { if (current) selected = true }
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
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
        if (current) {
            Icon(
                Icons.Default.Check,
                contentDescription = null,
                tint = colors.primary,
                modifier = Modifier.size(14.dp),
            )
        }
    }
}

@Composable
private fun EffortGlyph(effort: String?) {
    val filled = when (effort?.lowercase()) {
        "none" -> 0
        "minimal", "low" -> 1
        "medium", "default", "auto" -> 2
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
                Modifier
                    .size(2.dp, (3 + 2 * index).dp)
                    .background(if (index < filled) active else inactive, RoundedCornerShape(1.dp)),
            )
        }
    }
}

@Composable
private fun modelLabel(model: AgentModelUiState): String {
    val label = when (val phase = model.phase) {
        is ModelSwitchPhase.Pending -> phase.targetLabel
        else -> model.currentDetection()?.let { detected ->
            model.catalog?.optionFor(detected.id)?.label ?: detected.label
        }
    }
    return label?.takeIf { it.isNotBlank() } ?: stringResource(R.string.agent_model_chip)
}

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
                    .widthIn(min = MinTouchTarget)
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

/** The localized resource for a known effort id, or `null` for an unrecognised harness level. */
@StringRes
fun effortLabelResOrNull(level: String): Int? = when (level.trim().lowercase()) {
    "default" -> R.string.agent_model_effort_default
    "auto" -> R.string.agent_model_effort_auto
    "none" -> R.string.agent_model_effort_none
    "minimal" -> R.string.agent_model_effort_minimal
    "low" -> R.string.agent_model_effort_low
    "medium" -> R.string.agent_model_effort_medium
    "high" -> R.string.agent_model_effort_high
    "xhigh" -> R.string.agent_model_effort_xhigh
    "max" -> R.string.agent_model_effort_max
    "ultra" -> R.string.agent_model_effort_ultra
    else -> null
}

/** The localized name of a known effort level, using Medium for legacy callers that need a resource id. */
@StringRes
fun effortLabelRes(level: String): Int = effortLabelResOrNull(level) ?: R.string.agent_model_effort_medium

/** The localized display label for an effort level, falling back to the harness's own token if unknown. */
@Composable
fun effortDisplayLabel(level: String): String =
    effortLabelResOrNull(level)?.let { stringResource(it) }
        ?: level.trim().replaceFirstChar { it.uppercaseChar() }
