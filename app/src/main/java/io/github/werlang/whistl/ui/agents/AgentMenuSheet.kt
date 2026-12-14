package io.github.werlang.whistl.ui.agents

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.werlang.whistl.R
import io.github.werlang.whistl.data.LimitsResult
import io.github.werlang.whistl.domain.LimitWindow
import io.github.werlang.whistl.domain.ProviderLimits
import io.github.werlang.whistl.ui.components.MinTouchTarget
import io.github.werlang.whistl.ui.components.SheetDragHandle
import io.github.werlang.whistl.ui.components.whistlButtonColors
import io.github.werlang.whistl.ui.theme.LocalWhistlTokens
import io.github.werlang.whistl.ui.theme.WhistlMono

/** The test tag of the action sheet, so tests and screenshots can find it. */
const val AGENT_ACTIONS_SHEET_TAG: String = "agent-actions-sheet"

/** The test tag of the close confirmation's confirming button. */
const val AGENT_CLOSE_CONFIRM_TAG: String = "agent-close-confirm"

/** The test tag of the send-mode toggle row in the Agent screen's menu. */
const val AGENT_SEND_MODE_MENU_TAG: String = "agent-menu-send-mode"

/** Test tags for decorative leading icons in [AgentMenuSheet], so UI tests can verify icons exist without polluting TalkBack. */
const val AGENT_MENU_ICON_MODE_TAG: String = "agent-menu-icon-mode"
const val AGENT_MENU_ICON_SEND_MODE_TAG: String = "agent-menu-icon-send-mode"
const val AGENT_MENU_ICON_INTERRUPT_TAG: String = "agent-menu-icon-interrupt"
const val AGENT_MENU_ICON_CLOSE_TAG: String = "agent-menu-icon-close"
const val AGENT_MENU_ICON_RENAME_TAG: String = "agent-menu-icon-rename"
const val AGENT_MENU_ICON_PIN_TAG: String = "agent-menu-icon-pin"
const val AGENT_MENU_ICON_LIMITS_TAG: String = "agent-menu-icon-limits"

/** Leading icon size shared across overflow/hamburger action sheets. */
private val MENU_ICON_SIZE = 20.dp

/**
 * The optional surface switch the Agent screen adds to the sheet: Show chat or Show terminal. The label is localized by
 * the screen, because the sheet itself knows nothing about the agent's view mode; the Agents list and the Space detail
 * do not pass one, so their actions stay exactly as they were (SPEC §2.5).
 *
 * @property label the localized action label.
 * @property onSelect switches the surface; the sheet closes after it returns.
 * @property icon optional decorative leading icon for the target surface.
 */
data class AgentModeMenuAction(
    val label: String,
    val onSelect: () -> Unit,
    val icon: ImageVector? = null,
)

/**
 * The Agent screen's per-terminal send-mode toggle (`steer` / `queue`), kept in the menu so the composer never loses
 * typing width (SPEC §2.5).
 *
 * @property label localized label showing the active send mode.
 * @property contentDescription localized accessibility description naming both current state and toggle action.
 * @property icon decorative leading icon from `material-icons-core`.
 * @property onToggle switches and persists the terminal's send mode.
 */
data class AgentSendModeMenuAction(
    val label: String,
    val contentDescription: String,
    val icon: ImageVector,
    val onToggle: () -> Unit,
)

/** The Agent screen's model entry; it lives here because a model control must not take typing width. */
data class AgentModelMenuAction(val label: String, val contentDescription: String, val onSelect: () -> Unit)

/**
 * The action sheet of one agent (phase 9, SPEC §2.4): Interrupt, Close & Remove, Rename, Pin/Unpin, Check limits.
 *
 * The same sheet opens from the Agents list, from a space's agent rows and from the agent's own screen, so the actions are
 * the same and in the same order wherever an agent is shown. Close & Remove asks once, in the sheet itself, because
 * removing an agent cannot be undone.
 *
 * @param menu the row and, when renaming or confirming, the draft and the question.
 * @param onInterrupt asks the agent to stop what it is doing.
 * @param onAskClose turns the sheet into the close question.
 * @param onCancelClose goes back from the question.
 * @param onClose stops the agent and removes it.
 * @param onStartRename turns the sheet into the rename field.
 * @param onDraft receives every keystroke of the new name.
 * @param onConfirmRename saves the typed name.
 * @param onTogglePin pins the agent, or unpins it.
 * @param onShowLimits asks the agent's machine for its subscription limits.
 * @param onDismiss closes the sheet.
 * @param modeAction the Agent screen's optional Show chat / Show terminal action; absent elsewhere.
 * @param sendModeAction the Agent screen's optional Steer / Queue toggle; absent elsewhere.
 * @param modelAction the Agent screen's model picker entry; absent from other agent menus.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AgentMenuSheet(
    menu: AgentMenu,
    onInterrupt: () -> Unit,
    onAskClose: () -> Unit,
    onCancelClose: () -> Unit,
    onClose: () -> Unit,
    onStartRename: () -> Unit,
    onDraft: (String) -> Unit,
    onConfirmRename: () -> Unit,
    onTogglePin: () -> Unit,
    onShowLimits: () -> Unit,
    onDismiss: () -> Unit,
    modeAction: AgentModeMenuAction? = null,
    sendModeAction: AgentSendModeMenuAction? = null,
    modelAction: AgentModelMenuAction? = null,
) {
    val tokens = LocalWhistlTokens.current
    // Opens fully expanded: with the Agent screen's extra entries (mode, send mode, model), all actions must be visible at once.
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        dragHandle = { SheetDragHandle() },
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        modifier = Modifier.testTag(AGENT_ACTIONS_SHEET_TAG),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 20.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = menu.row.name,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = menu.row.address,
                style = MaterialTheme.typography.bodySmall,
                color = tokens.dim,
            )
            when {
                menu.confirmingClose -> {
                    // Closing cannot be undone, so the sheet asks first, in place of the actions. The question is the same
                    // wherever the sheet was opened (SPEC §3).
                    Text(
                        text = stringResource(R.string.agents_close_title, menu.row.name),
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = stringResource(R.string.agents_close_text),
                        style = MaterialTheme.typography.bodyMedium,
                        color = tokens.muted,
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    ) {
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = onCancelClose, modifier = Modifier.heightIn(min = MinTouchTarget)) {
                            Text(stringResource(R.string.common_cancel))
                        }
                        Button(
                            onClick = onClose,
                            colors = whistlButtonColors(
                                containerColor = MaterialTheme.colorScheme.error,
                                contentColor = MaterialTheme.colorScheme.onError,
                            ),
                            modifier = Modifier.heightIn(min = MinTouchTarget).testTag(AGENT_CLOSE_CONFIRM_TAG),
                        ) {
                            Text(stringResource(R.string.agents_action_close))
                        }
                    }
                }
                menu.renaming -> {
                    OutlinedTextField(
                        value = menu.draft,
                        onValueChange = onDraft,
                        singleLine = true,
                        label = { Text(stringResource(R.string.agents_rename_label)) },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp).heightIn(min = 56.dp),
                    )
                    TextButton(
                        onClick = onConfirmRename,
                        enabled = menu.draft.isNotBlank(),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    ) {
                        Text(stringResource(R.string.agents_rename_save))
                    }
                }
                else -> {
                    // The Agent screen's own surface switch. The sheet closes after the switch, as it does for Pin/Unpin;
                    // the list and the Space detail pass no mode action, so their menus keep the same five actions.
                    modeAction?.let { action ->
                        SheetAction(
                            label = action.label,
                            onClick = {
                                action.onSelect()
                                onDismiss()
                            },
                            leadingIcon = action.icon?.let { vector ->
                                { tint ->
                                    Icon(
                                        imageVector = vector,
                                        contentDescription = null,
                                        tint = tint,
                                        modifier = Modifier.size(MENU_ICON_SIZE).testTag(AGENT_MENU_ICON_MODE_TAG),
                                    )
                                }
                            },
                        )
                    }
                    sendModeAction?.let { action ->
                        SheetAction(
                            label = action.label,
                            onClick = action.onToggle,
                            contentDescription = action.contentDescription,
                            leadingIcon = { tint ->
                                Icon(
                                    imageVector = action.icon,
                                    contentDescription = null,
                                    tint = tint,
                                    modifier = Modifier.size(MENU_ICON_SIZE).testTag(AGENT_MENU_ICON_SEND_MODE_TAG),
                                )
                            },
                            modifier = Modifier.testTag(AGENT_SEND_MODE_MENU_TAG),
                        )
                    }
                    // The model entry deliberately carries no invented icon (SPEC §3).
                    modelAction?.let { action ->
                        SheetAction(
                            label = action.label,
                            onClick = {
                                action.onSelect()
                                onDismiss()
                            },
                            contentDescription = action.contentDescription,
                        )
                    }
                    // A finished agent has nothing to interrupt; the other actions always make sense.
                    if (menu.row.live) {
                        SheetAction(
                            label = stringResource(R.string.agents_action_interrupt),
                            onClick = onInterrupt,
                            leadingIcon = { tint ->
                                Icon(
                                    imageVector = Icons.Filled.Close,
                                    contentDescription = null,
                                    tint = tint,
                                    modifier = Modifier.size(MENU_ICON_SIZE).testTag(AGENT_MENU_ICON_INTERRUPT_TAG),
                                )
                            },
                        )
                    }
                    SheetAction(
                        label = stringResource(R.string.agents_action_close),
                        onClick = onAskClose,
                        danger = true,
                        leadingIcon = { tint ->
                            Icon(
                                imageVector = Icons.Filled.Delete,
                                contentDescription = null,
                                tint = tint,
                                modifier = Modifier.size(MENU_ICON_SIZE).testTag(AGENT_MENU_ICON_CLOSE_TAG),
                            )
                        },
                    )
                    SheetAction(
                        label = stringResource(R.string.agents_action_rename),
                        onClick = onStartRename,
                        leadingIcon = { tint ->
                            Icon(
                                imageVector = Icons.Filled.Edit,
                                contentDescription = null,
                                tint = tint,
                                modifier = Modifier.size(MENU_ICON_SIZE).testTag(AGENT_MENU_ICON_RENAME_TAG),
                            )
                        },
                    )
                    SheetAction(
                        label = stringResource(if (menu.row.pinned) R.string.agents_action_unpin else R.string.agents_action_pin),
                        onClick = onTogglePin,
                        leadingIcon = { tint ->
                            Icon(
                                painter = painterResource(R.drawable.ic_pin),
                                contentDescription = null,
                                tint = tint,
                                modifier = Modifier.size(MENU_ICON_SIZE).testTag(AGENT_MENU_ICON_PIN_TAG),
                            )
                        },
                    )
                    // The limits belong to the machine the agent runs on, not to the agent: the sheet says so in its header
                    // and shows every provider that answered there (0.7.5).
                    SheetAction(
                        label = stringResource(R.string.agents_action_limits),
                        onClick = onShowLimits,
                        leadingIcon = { tint ->
                            Icon(
                                imageVector = Icons.Filled.Info,
                                contentDescription = null,
                                tint = tint,
                                modifier = Modifier.size(MENU_ICON_SIZE).testTag(AGENT_MENU_ICON_LIMITS_TAG),
                            )
                        },
                    )
                    AgentLimitsBlock(menu.limitsLoading, menu.limits)
                }
            }
        }
    }
}

/**
 * One action of the sheet. A danger action (Close & Remove) is written in the error colour, so it reads as destructive
 * before it is tapped. When [leadingIcon] is provided, it renders decoratively to the left of the label while keeping
 * the 48 dp minimum touch target (SPEC §3).
 *
 * @param label the action's text.
 * @param onClick called when the action is tapped.
 * @param danger whether the action is destructive.
 * @param contentDescription optional semantic override for the action label.
 * @param leadingIcon optional decorative icon receiving the resolved content tint.
 * @param modifier optional modifier for the action button.
 */
@Composable
private fun SheetAction(
    label: String,
    onClick: () -> Unit,
    danger: Boolean = false,
    contentDescription: String? = null,
    leadingIcon: (@Composable (Color) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    TextButton(
        onClick = onClick,
        modifier = modifier.fillMaxWidth().heightIn(min = 48.dp),
    ) {
        val tint = if (danger) MaterialTheme.colorScheme.error else LocalContentColor.current
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (leadingIcon != null) {
                leadingIcon(tint)
                Spacer(Modifier.width(12.dp))
            }
            Text(
                text = label,
                color = if (danger) MaterialTheme.colorScheme.error else Color.Unspecified,
                modifier = Modifier.weight(1f).then(
                    if (contentDescription == null) Modifier else Modifier.semantics {
                        this.contentDescription = contentDescription
                    },
                ),
            )
        }
    }
}

/**
 * The limits inside the action sheet: what the agent's machine reported, provider by provider.
 *
 * While the command runs, a line says so; when it answers, each provider gets its windows with the share left and the reset;
 * when it cannot answer, the reason is shown as written. A failed provider is not hidden: "could not ask" and "nothing
 * left" must not look alike.
 *
 * @param loading whether the command is still running.
 * @param result the answer, or `null` before the user asked.
 */
@Composable
fun AgentLimitsBlock(loading: Boolean, result: LimitsResult?) {
    val tokens = LocalWhistlTokens.current
    if (!loading && result == null) return
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 320.dp)
            .verticalScroll(rememberScrollState())
            .padding(top = 4.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        when {
            loading -> Text(
                text = stringResource(R.string.agents_limits_loading),
                style = MaterialTheme.typography.bodySmall,
                color = tokens.dim,
            )
            result is LimitsResult.Done && result.report.providers.isEmpty() -> Text(
                text = stringResource(R.string.agents_limits_none),
                style = MaterialTheme.typography.bodySmall,
                color = tokens.dim,
            )
            result is LimitsResult.Done -> result.report.providers.forEach { provider ->
                Text(
                    text = provider.title,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                if (!provider.ok) {
                    val failure = limitsFailure(provider)
                    Text(
                        text = failure.text?.let { stringResource(it) }
                            ?: provider.error.orEmpty().ifEmpty { stringResource(R.string.agents_limits_failed) },
                        style = MaterialTheme.typography.bodySmall,
                        color = when (failure.tone) {
                            LimitsFailureTone.Notice -> tokens.dim
                            LimitsFailureTone.Warning -> tokens.working
                            LimitsFailureTone.Error -> tokens.blocked
                        },
                    )
                } else {
                    provider.windows.forEach { window -> LimitRow(window, provider.cached) }
                }
            }
            result is LimitsResult.Failed -> Text(
                text = result.why,
                style = MaterialTheme.typography.bodySmall,
                color = tokens.blocked,
            )
            result is LimitsResult.Offline -> Text(
                text = stringResource(R.string.agents_limits_offline),
                style = MaterialTheme.typography.bodySmall,
                color = tokens.blocked,
            )
        }
    }
}

/** How loud a failed provider reads: a pending setup is a notice, an expired token a warning, anything else an error. */
internal enum class LimitsFailureTone { Notice, Warning, Error }

/**
 * What a failed provider shows.
 *
 * @property text the string resource for a failure the command explained, `null` when the provider's own reason is shown.
 * @property tone how loud the line is.
 */
internal data class LimitsFailure(@StringRes val text: Int?, val tone: LimitsFailureTone)

/**
 * The words and tone of a failed provider.
 *
 * The command sends a stable code for the Claude failures the app can explain, so the sheet says what to do instead of
 * repeating the machine's sentence. Pending setup is neutral, an expired token is a warning, and a provider without a code
 * keeps its own reason as an error.
 *
 * @param provider the provider that did not answer.
 * @return the string resource to show, or `null` for [ProviderLimits.error], and the tone.
 */
internal fun limitsFailure(provider: ProviderLimits): LimitsFailure = when (provider.errorCode) {
    "claude_token_setup_required" ->
        LimitsFailure(R.string.agents_limits_claude_setup, LimitsFailureTone.Notice)
    "claude_not_configured" ->
        LimitsFailure(R.string.agents_limits_claude_not_configured, LimitsFailureTone.Notice)
    "claude_token_expired" ->
        LimitsFailure(R.string.agents_limits_claude_expired, LimitsFailureTone.Warning)
    else -> LimitsFailure(null, LimitsFailureTone.Error)
}

/** One window: its name, the bar, and what is left with the reset time. */
@Composable
private fun LimitRow(window: LimitWindow, cached: Boolean) {
    val tokens = LocalWhistlTokens.current
    val used = window.usedPercent
    val color = when {
        used == null -> tokens.muted
        used >= 90 -> tokens.blocked
        used >= 70 -> tokens.working
        else -> tokens.done
    }
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        // The name on the left, the numbers on the right: on a phone the single line clipped the numbers, which are the
        // part that matters.
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = window.label,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = WhistlMono,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = limitText(used, window.resetsAtMs, cached),
                style = MaterialTheme.typography.bodySmall,
                fontFamily = WhistlMono,
                color = color,
                maxLines = 1,
            )
        }
        // The bar is what makes 91% and 96% different at a glance.
        LinearProgressIndicator(
            progress = { ((used ?: 0.0) / 100.0).toFloat().coerceIn(0f, 1f) },
            color = color,
            trackColor = tokens.field,
            modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)),
        )
    }
}

/**
 * "22 left · 4h 59m", or "—" when the provider gave no percentage.
 *
 * @param used the percentage spent, or `null`.
 * @param resetsAtMs when the window resets, or `null`.
 * @param cached whether these numbers are the last good answer.
 * @return the label.
 */
@Composable
private fun limitText(used: Double?, resetsAtMs: Long?, cached: Boolean): String {
    if (used == null) return stringResource(R.string.agents_limits_unknown)
    val remaining = (100 - used).toInt()
    val left = pluralStringResource(R.plurals.agents_limits_left, remaining, remaining)
    val reset = resetIn(resetsAtMs)
    val cachedWord = stringResource(R.string.agents_limits_cached)
    // Every composition is a string resource, so a separator or a dash can be translated with the rest of the sentence.
    return when {
        reset != null && cached -> stringResource(R.string.agents_limits_join3, left, reset, cachedWord)
        reset != null -> stringResource(R.string.agents_limits_join, left, reset)
        cached -> stringResource(R.string.agents_limits_join, left, cachedWord)
        else -> left
    }
}

/**
 * The time until a window resets: "4h 59m", "3d 4h", or `null` when unknown.
 *
 * @param resetsAtMs the reset time in Unix milliseconds.
 * @return the label, or `null`.
 */
@Composable
private fun resetIn(resetsAtMs: Long?): String? {
    if (resetsAtMs == null) return null
    val left = resetsAtMs - System.currentTimeMillis()
    if (left <= 0) return stringResource(R.string.machine_limits_reset_now)
    val minutes = left / 60_000
    val days = minutes / 1_440
    val hours = (minutes % 1_440) / 60
    val rest = minutes % 60
    return when {
        days > 0 -> stringResource(R.string.machine_limits_reset_days, days, hours)
        hours > 0 -> stringResource(R.string.machine_limits_reset_hours, hours, rest)
        else -> stringResource(R.string.machine_limits_reset_minutes, rest)
    }
}
