package io.github.werlang.whistl.ui.agent

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.key
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.werlang.whistl.R
import io.github.werlang.whistl.core.chat.ChatFileChange
import io.github.werlang.whistl.core.chat.ChatItem
import io.github.werlang.whistl.core.chat.ChatToolAction
import io.github.werlang.whistl.core.chat.changeTotals
import io.github.werlang.whistl.core.chat.ChatNoticeKind
import io.github.werlang.whistl.core.chat.ChatNoticeLevel
import io.github.werlang.whistl.core.chat.ChatQuestionStatus
import io.github.werlang.whistl.core.chat.ChatToolStatus
import io.github.werlang.whistl.data.FontSize
import io.github.werlang.whistl.data.TerminalReach
import io.github.werlang.whistl.domain.CellColor
import io.github.werlang.whistl.domain.CellRun
import io.github.werlang.whistl.domain.CellStyle
import io.github.werlang.whistl.domain.MouseTrackingMode
import io.github.werlang.whistl.domain.ShortcutBar
import io.github.werlang.whistl.domain.ShortcutKey
import io.github.werlang.whistl.domain.TerminalFrame
import io.github.werlang.whistl.domain.TerminalGrid
import io.github.werlang.whistl.domain.TerminalGridMetrics
import io.github.werlang.whistl.domain.TerminalSelection
import io.github.werlang.whistl.platform.AndroidClipboardWriter
import io.github.werlang.whistl.ui.components.MinTouchTarget
import io.github.werlang.whistl.ui.keyNameRes
import io.github.werlang.whistl.ui.agents.AgentMenu
import io.github.werlang.whistl.ui.agents.AgentMenuSheet
import io.github.werlang.whistl.ui.agents.AgentModeMenuAction
import io.github.werlang.whistl.ui.agents.AgentModelMenuAction
import io.github.werlang.whistl.ui.agents.AgentRow
import io.github.werlang.whistl.ui.machines.ClipboardWriter
import io.github.werlang.whistl.ui.theme.LocalWhistlTokens
import io.github.werlang.whistl.ui.theme.WhistlTokens
import io.github.werlang.whistl.ui.theme.WhistlMono
import io.github.werlang.whistl.ui.theme.WhistlTerminalText
import kotlin.math.max
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/** The test tag of the Agent screen, so a navigation test can see that it opened. */
const val AGENT_SCREEN_TAG: String = "agent-screen"

/** The test tag of the terminal output: its lines are separate semantics nodes inside it (phase 7 r6, row 13). */
const val AGENT_OUTPUT_TAG: String = "agent-output"

/** The test tag of the floating selection action bar shown after a long press on the terminal. */
const val AGENT_SELECTION_BAR_TAG: String = "agent-selection-bar"

/** The test tag of the Copy action in the terminal selection bar. */
const val AGENT_SELECTION_COPY_TAG: String = "agent-selection-copy"

/** The test tag of the Cancel action in the terminal selection bar. */
const val AGENT_SELECTION_CANCEL_TAG: String = "agent-selection-cancel"

/**
 * The Agent screen (SPEC §2.5): a full-height terminal, the status bar, the shortcut keys in Settings order, the text field and
 * Send. Its overflow opens the same action sheet as the Agents list and the Space detail; Close & Remove asks in the sheet,
 * then closes the screen.
 *
 * @param viewModel the screen's state and events.
 * @param onBack called when the screen closes: the back arrow, or the agent was closed and removed.
 * @param clipboard copies selected terminal text to the system clipboard.
 * @param modifier the modifier for the screen.
 */
@Composable
fun AgentScreen(
    viewModel: AgentViewModel,
    onBack: () -> Unit,
    clipboard: ClipboardWriter? = null,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsState()
    val context = LocalContext.current
    val writer = clipboard ?: remember(context) { AndroidClipboardWriter(context) }
    LaunchedEffect(state.closed) {
        if (state.closed) onBack()
    }
    AgentContent(
        state = state,
        onBack = onBack,
        onKey = viewModel::onKey,
        onInputChange = viewModel::onInputChange,
        onSend = viewModel::onSend,
        onSendKeys = viewModel::onSendKeys,
        onOpenMenu = viewModel::onOpenMenu,
        onCloseMenu = viewModel::onCloseMenu,
        onInterrupt = viewModel::onInterrupt,
        onAskClose = viewModel::onAskClose,
        onCancelClose = viewModel::onCancelClose,
        onConfirmClose = viewModel::onConfirmClose,
        onStartRename = viewModel::onStartRename,
        onRenameDraft = viewModel::onRenameDraft,
        onConfirmRename = viewModel::onConfirmRename,
        onTogglePin = viewModel::onTogglePin,
        onShowLimits = viewModel::onShowLimits,
        onReconnect = viewModel::onReconnect,
        onPaneSize = viewModel::onPaneSize,
        onTerminalClick = viewModel::onTerminalClick,
        onCopySelection = writer::copy,
        onMode = viewModel::onMode,
        onScreenVisible = viewModel::onScreenVisible,
        onLifecycleStarted = viewModel::onLifecycleStarted,
        onRetryChat = viewModel::onRetryChat,
        onLoadEarlierChat = viewModel::onLoadEarlierChat,
        onLoadLaterChat = viewModel::onLoadLaterChat,
        onSeekPrompt = viewModel::onSeekPrompt,
        onCancelSeek = viewModel::onCancelSeek,
        onOutlineOpen = viewModel::onOutlineOpen,
        onJumpToLatestChat = viewModel::onJumpToLatestChat,
        onChatReadingTail = viewModel::onChatReadingTail,
        onAnswerQuestion = viewModel::onAnswerQuestion,
        onCancelQuestion = viewModel::onCancelQuestion,
        onOpenModelPicker = viewModel::onOpenModelPicker,
        onCloseModelPicker = viewModel::onCloseModelPicker,
        onOpenModelList = viewModel::onOpenModelList,
        onBackToEffort = viewModel::onBackToEffort,
        onEffortDrag = viewModel::onEffortSliderDrag,
        onEffortRelease = viewModel::onEffortSliderRelease,
        onSelectEffortStop = viewModel::onSelectEffortStop,
        onApplyStagedModel = viewModel::onApplyStagedModel,
        onCancelStagedModel = viewModel::onCancelStagedModel,
        onModelSearch = viewModel::onModelSearchChange,
        onSelectModel = viewModel::onSelectModel,
        onToggleCustomModel = viewModel::onToggleCustomModel,
        onCustomModelChange = viewModel::onCustomModelChange,
        onSubmitCustomModel = viewModel::onSubmitCustomModel,
        onOpenNativeModelPicker = viewModel::onOpenNativeModelPicker,
        modifier = modifier,
    )
}

/** The screen without its view model: what it shows, and the events it reports. */
@Composable
fun AgentContent(
    state: AgentUiState,
    onBack: () -> Unit,
    onKey: (ShortcutKey) -> Unit,
    onInputChange: (TextFieldValue) -> Unit,
    onSend: () -> Unit,
    onSendKeys: () -> Unit,
    onOpenMenu: () -> Unit,
    onCloseMenu: () -> Unit,
    onInterrupt: () -> Unit,
    onAskClose: () -> Unit,
    onCancelClose: () -> Unit,
    onConfirmClose: () -> Unit,
    onStartRename: () -> Unit = {},
    onRenameDraft: (String) -> Unit = {},
    onConfirmRename: () -> Unit = {},
    onTogglePin: () -> Unit = {},
    onShowLimits: () -> Unit = {},
    onReconnect: () -> Unit = {},
    onPaneSize: (Int, Int) -> Unit = { _, _ -> },
    onTerminalClick: (Int, Int) -> Unit = { _, _ -> },
    onTerminalTap: () -> Unit = {},
    onCopySelection: (String) -> Unit = {},
    onMode: (AgentViewMode) -> Unit = {},
    onScreenVisible: (Boolean) -> Unit = {},
    onLifecycleStarted: (Boolean) -> Unit = {},
    onRetryChat: () -> Unit = {},
    onLoadEarlierChat: (Boolean) -> Unit = {},
    onLoadLaterChat: () -> Unit = {},
    onSeekPrompt: (Long) -> Unit = {},
    onCancelSeek: () -> Unit = {},
    onOutlineOpen: (Boolean) -> Unit = {},
    onJumpToLatestChat: () -> Unit = {},
    onChatReadingTail: (Boolean) -> Unit = {},
    onAnswerQuestion: (Long, Int) -> Unit = { _, _ -> },
    onCancelQuestion: (Long) -> Unit = {},
    onOpenModelPicker: () -> Unit = {},
    onCloseModelPicker: () -> Unit = {},
    onOpenModelList: () -> Unit = {},
    onBackToEffort: () -> Unit = {},
    onEffortDrag: (Float) -> Unit = {},
    onEffortRelease: () -> Unit = {},
    onSelectEffortStop: (Int) -> Unit = {},
    onApplyStagedModel: () -> Unit = {},
    onCancelStagedModel: () -> Unit = {},
    onModelSearch: (String) -> Unit = {},
    onSelectModel: (String) -> Unit = {},
    onToggleCustomModel: () -> Unit = {},
    onCustomModelChange: (String) -> Unit = {},
    onSubmitCustomModel: () -> Unit = {},
    onOpenNativeModelPicker: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val lifecycle = LocalLifecycleOwner.current
    DisposableEffect(lifecycle) {
        onScreenVisible(true)
        onLifecycleStarted(lifecycle.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START) onLifecycleStarted(true)
            if (event == Lifecycle.Event.ON_STOP) onLifecycleStarted(false)
        }
        lifecycle.lifecycle.addObserver(observer)
        onDispose {
            lifecycle.lifecycle.removeObserver(observer)
            onScreenVisible(false)
            onLifecycleStarted(false)
        }
    }
    // Tapping the terminal asks for the keyboard, which is the only way in while the field is the way in (0.6.0).
    var keyboardRequest by remember { mutableStateOf(0) }
    // Hoisted so switching surfaces does not lose where the user was reading in the terminal or whether output was
    // still following the bottom (SPEC §2.5).
    val terminalScroll = rememberScrollState()
    var terminalFollowsBottom by remember { mutableStateOf(true) }
    val pickerOpen = state.model.pickerOpen && state.model.catalog != null
    val pickerBounds = remember { ModelPickerBounds() }
    val dismissPicker by rememberUpdatedState(onCloseModelPicker)
    var headerHeight by remember { mutableIntStateOf(0) }
    BackHandler(enabled = pickerOpen) { dismissPicker() }
    val outsideDismiss = if (pickerOpen) {
        Modifier.pointerInput(pickerBounds) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                // Leave the press available to the action it hit, including the agent's menu.
                if (pickerBounds.isOutside(down.position)) dismissPicker()
            }
        }
    } else {
        Modifier
    }
    Box(
        modifier = modifier.fillMaxSize().testTag(AGENT_SCREEN_TAG)
            .onGloballyPositioned { pickerBounds.screen = it }
            .then(outsideDismiss),
    ) {
        Column(Modifier.fillMaxSize()) {
            AgentHeader(
                state = state,
                onBack = onBack,
                onReconnect = onReconnect,
                onOptions = onOpenMenu,
                onMode = onMode,
                modifier = Modifier.onSizeChanged { headerHeight = it.height },
            )
            when (state.mode) {
                AgentViewMode.Terminal -> TerminalOutput(
                    state = state,
                    onPaneSize = onPaneSize,
                    onPage = { forward -> onKey(if (forward) ShortcutKey.PG_DN else ShortcutKey.PG_UP) },
                    onTap = {
                        keyboardRequest++
                        onTerminalTap()
                    },
                    onTerminalClick = onTerminalClick,
                    onCopySelection = onCopySelection,
                    scroll = terminalScroll,
                    followsBottom = terminalFollowsBottom,
                    onFollowsBottomChange = { terminalFollowsBottom = it },
                    modifier = Modifier.weight(1f),
                )

                AgentViewMode.Chat -> key(state.machineId, state.address) {
                    ChatTranscript(
                        state = state.chat,
                        onLoadEarlier = onLoadEarlierChat,
                        onLoadLater = onLoadLaterChat,
                        onSeekPrompt = onSeekPrompt,
                        onCancelSeek = onCancelSeek,
                        onOutlineOpen = onOutlineOpen,
                        onRetry = onRetryChat,
                        onJumpToLatest = onJumpToLatestChat,
                        onReadingTail = onChatReadingTail,
                        canAnswerQuestions = state.canType,
                        onAnswerQuestion = onAnswerQuestion,
                        onCancelQuestion = onCancelQuestion,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            StatusBar(state = state)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag(AGENT_COMPOSER_TAG)
                    .background(MaterialTheme.colorScheme.background)
                    .padding(start = COMPOSER_GUTTER, end = COMPOSER_GUTTER, top = 8.dp, bottom = 14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // The line the user types, compact, right under the status bar, with Send beside it (0.6.0). The same
                // composer feeds both surfaces: chat and terminal both send through terminal.send.
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val compact = maxWidth < 340.dp
                    // At 320 dp, reclaim the outer gutters and gap so the field still gets 85% of the full row.
                    InputRow(
                        state = state,
                        onInput = onInputChange,
                        onSend = onSend,
                        onSendKeys = onSendKeys,
                        keyboardRequest = keyboardRequest,
                        modifier = if (compact) {
                            Modifier.offset(x = -COMPOSER_GUTTER).requiredWidth(maxWidth + COMPOSER_GUTTER * 2)
                        } else Modifier,
                        sendGap = if (compact) 0.dp else INPUT_SEND_GAP,
                    )
                }
                // Shortcuts and VT gestures belong to the terminal surface only (SPEC §2.5).
                if (state.mode == AgentViewMode.Terminal) {
                    KeyBar(state = state, onKey = onKey)
                }
            }
        }
        if (pickerOpen && headerHeight > 0) {
            val headerHeightDp = with(LocalDensity.current) { headerHeight.toDp() }
            Box(
                modifier = Modifier.matchParentSize().padding(top = headerHeightDp + 4.dp, end = COMPOSER_GUTTER),
                contentAlignment = Alignment.TopEnd,
            ) {
                ModelPickerPopover(
                    model = state.model,
                    onOpenModelList = onOpenModelList,
                    onBackToEffort = onBackToEffort,
                    onEffortDrag = onEffortDrag,
                    onEffortRelease = onEffortRelease,
                    onSelectEffortStop = onSelectEffortStop,
                    onApplyStagedModel = onApplyStagedModel,
                    onCancelStagedModel = onCancelStagedModel,
                    onSelectModel = onSelectModel,
                    onSearch = onModelSearch,
                    onToggleCustom = onToggleCustomModel,
                    onCustomChange = onCustomModelChange,
                    onSubmitCustom = onSubmitCustomModel,
                    onNativePicker = onOpenNativeModelPicker,
                    modifier = Modifier.onGloballyPositioned { pickerBounds.popover = it },
                )
            }
        }
    }
    if (state.menuOpen) {
        // The same sheet the Agents list and the Space detail open: the agent's own screen adds no second menu and no
        // second confirmation (SPEC §2.4, §2.5).
        AgentMenuSheet(
            menu = AgentMenu(
                row = AgentRow(
                    machineId = state.machineId,
                    address = state.address,
                    name = state.name,
                    status = state.status,
                    waiting = state.statusLabel == AgentStatusLabel.NeedsYou,
                    live = state.live,
                    machineName = state.machineName,
                    spaceName = state.spaceName,
                    pinned = state.pinned,
                ),
                renaming = state.renaming,
                draft = state.renameDraft,
                confirmingClose = state.confirmingClose,
                limits = state.limits,
                limitsLoading = state.limitsLoading,
            ),
            onInterrupt = onInterrupt,
            onAskClose = onAskClose,
            onCancelClose = onCancelClose,
            onClose = onConfirmClose,
            onStartRename = onStartRename,
            onDraft = onRenameDraft,
            onConfirmRename = onConfirmRename,
            onTogglePin = onTogglePin,
            onShowLimits = onShowLimits,
            onDismiss = onCloseMenu,
            modeAction = AgentModeMenuAction(
                label = stringResource(
                    if (state.mode == AgentViewMode.Chat) R.string.agent_mode_show_terminal
                    else R.string.agent_mode_show_chat,
                ),
                onSelect = {
                    onMode(
                        if (state.mode == AgentViewMode.Chat) AgentViewMode.Terminal
                        else AgentViewMode.Chat,
                    )
                },
            ),
            modelAction = state.model.catalog?.let {
                AgentModelMenuAction(
                    label = stringResource(R.string.agent_model_menu_action),
                    contentDescription = stringResource(R.string.agent_model_menu_description),
                    onSelect = onOpenModelPicker,
                )
            },
        )
    }
}

private class ModelPickerBounds {
    var screen: LayoutCoordinates? = null
    var popover: LayoutCoordinates? = null

    fun isOutside(position: Offset): Boolean {
        val parent = screen?.takeIf { it.isAttached } ?: return false
        return listOf(popover).none { child ->
            child != null && child.isAttached && parent.localBoundingBoxOf(child).contains(position)
        }
    }
}

/** The test tag of the header's current-mode button: Chat in Chat, Terminal in Terminal. */
const val AGENT_MODE_TAG: String = "agent-mode"

/** The test tag of the header row, whose bottom edge is where the terminal viewport must start. */
const val AGENT_HEADER_TAG: String = "agent-header"

/**
 * The header: back, the name and address, Reconnect while the machine can be retried, the current mode and the options
 * button (SPEC §2.5). The mode control is the narrow, always-present way into the other surface; the action sheet repeats
 * it in words for discoverability and TalkBack.
 */
@Composable
private fun AgentHeader(
    state: AgentUiState,
    onBack: () -> Unit,
    onReconnect: () -> Unit,
    onOptions: () -> Unit,
    onMode: (AgentViewMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .testTag(AGENT_HEADER_TAG)
            .padding(start = 4.dp, end = 4.dp, top = 8.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack, modifier = Modifier.size(MinTouchTarget)) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.common_back))
        }
        Row(
            modifier = Modifier.weight(1f).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            Text(
                text = state.name,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = state.address,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = WhistlMono,
                color = LocalWhistlTokens.current.dim,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (state.canReconnect) {
            // The status lives only in the status bar; the header's job while the machine is down is the way back (SPEC §2.5).
            TextButton(onClick = onReconnect, modifier = Modifier.heightIn(min = MinTouchTarget)) {
                Text(stringResource(R.string.machine_reconnect))
            }
        }
        // The icon is the surface that is showing now — a chat bubble in Chat, a terminal prompt in Terminal — so the
        // current state is readable without a label and the action is the other surface. The description says both.
        val inChat = state.mode == AgentViewMode.Chat
        IconButton(
            onClick = { onMode(if (inChat) AgentViewMode.Terminal else AgentViewMode.Chat) },
            modifier = Modifier.size(MinTouchTarget).testTag(AGENT_MODE_TAG),
        ) {
            Icon(
                imageVector = if (inChat) ChatModeIcon else TerminalModeIcon,
                contentDescription = stringResource(
                    if (inChat) R.string.agent_mode_description_chat
                    else R.string.agent_mode_description_terminal,
                ),
            )
        }
        IconButton(onClick = onOptions, modifier = Modifier.size(MinTouchTarget)) {
            Icon(Icons.Default.MoreVert, contentDescription = stringResource(R.string.agent_options))
        }
    }
}

/** The terminal's padding inside its box, in dp. */
private val TERMINAL_PADDING: Dp = 12.dp

/**
 * The Chat mode icon: a speech bubble with a tail. It is the current surface shown in the header, not an action glyph
 * from a palette the app already has; material-icons-core carries no chat or terminal shape, and the app keeps its icon set
 * explicit instead of adding the extended dependency (SPEC §2.5).
 */
private val ChatModeIcon: ImageVector = ImageVector.Builder(
    name = "ChatMode",
    defaultWidth = 24.dp,
    defaultHeight = 24.dp,
    viewportWidth = 24f,
    viewportHeight = 24f,
).apply {
    path(fill = SolidColor(Color.White)) {
        moveTo(4f, 4f)
        lineTo(20f, 4f)
        lineTo(20f, 17f)
        lineTo(9f, 17f)
        lineTo(5f, 21f)
        lineTo(5f, 17f)
        lineTo(4f, 17f)
        close()
    }
}.build()

/**
 * The Terminal mode icon: a screen outline with a prompt chevron and a cursor line, the visual shorthand for a shell. It
 * is the current surface shown in the header (SPEC §2.5).
 */
private val TerminalModeIcon: ImageVector = ImageVector.Builder(
    name = "TerminalMode",
    defaultWidth = 24.dp,
    defaultHeight = 24.dp,
    viewportWidth = 24f,
    viewportHeight = 24f,
).apply {
    path(
        fill = null,
        stroke = SolidColor(Color.White),
        strokeLineWidth = 2f,
    ) {
        moveTo(3f, 4f)
        lineTo(21f, 4f)
        lineTo(21f, 20f)
        lineTo(3f, 20f)
        close()
    }
    path(fill = SolidColor(Color.White)) {
        moveTo(6.5f, 8.5f)
        lineTo(11f, 12f)
        lineTo(6.5f, 15.5f)
        lineTo(8f, 17f)
        lineTo(14f, 12f)
        lineTo(8f, 7f)
        close()
    }
    path(fill = SolidColor(Color.White)) {
        moveTo(13f, 16f)
        lineTo(18f, 16f)
        lineTo(18f, 17.5f)
        lineTo(13f, 17.5f)
        close()
    }
}.build()

/**
 * Repeats [onPress] while the control is held, after [ARROW_HOLD_MS] and then every [ARROW_REPEAT_MS] (0.6.3). A tap and a
 * drag send nothing here: the control's own click handles the tap, and a drag along the scrolling bar is a scroll.
 *
 * @param enabled whether the control takes input at all.
 * @param onPress called for every repeat.
 */
private fun Modifier.holdToRepeat(enabled: Boolean, onPress: () -> Unit): Modifier =
    if (!enabled) {
        this
    } else {
        pointerInput(onPress) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val held = withTimeoutOrNull(ARROW_HOLD_MS) {
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: return@withTimeoutOrNull true
                        if (!change.pressed) return@withTimeoutOrNull true
                        if (change.positionChange().getDistance() > viewConfiguration.touchSlop) {
                            return@withTimeoutOrNull true
                        }
                    }
                    @Suppress("UNREACHABLE_CODE")
                    true
                }
                if (held != null) return@awaitEachGesture
                var finished = false
                while (!finished) {
                    val tick = withTimeoutOrNull(ARROW_REPEAT_MS) {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: return@withTimeoutOrNull true
                            if (!change.pressed) return@withTimeoutOrNull true
                            if (change.positionChange().getDistance() > viewConfiguration.touchSlop) {
                                return@withTimeoutOrNull true
                            }
                        }
                        @Suppress("UNREACHABLE_CODE")
                        true
                    }
                    finished = tick != null
                    if (!finished) onPress()
                }
            }
        }
    }

/** How long an arrow is held before it starts repeating, long enough that a tap is never a repeat (0.5.8). */
private const val ARROW_HOLD_MS: Long = 400L

/** How fast a held arrow repeats once the hold has begun (0.5.8). */
private const val ARROW_REPEAT_MS: Long = 120L

/** The width of one arrow cell: narrower than a 48 dp target, tall as one, so four arrows still fit a thumb's reach. */
private val ARROW_CELL_WIDTH: Dp = 40.dp

/**
 * How far a finger travels before the pane pages the screen instead of scrolling it (0.5.7). A full-screen program keeps
 * no scrollback — there is nothing above its screen — so a drag there pages the program's own view.
 */
private val SCROLL_PAGE_STEP: Dp = 28.dp

/** Glyphs measured to find one cell's width: a long run averages out the rounding of a single one. */
private const val CELL_PROBE_GLYPHS: Int = 10

/** How much smaller the terminal font is while the keyboard is open, so the shorter pane still shows readable rows. */
private const val IME_FONT_SCALE: Float = 0.85f

/** The opacity of dim text. */
private const val DIM_ALPHA: Float = 0.6f

/** The opacity of a disabled control, matching the composer's field (SPEC §2.5, §3). */
private const val DISABLED_ALPHA: Float = 0.38f

/** How much thicker a heavy box line is drawn than a light one. */
private const val HEAVY_STROKE_FACTOR: Float = 2f

/** How many run layouts are kept before the cache is emptied: a screen of history is far below it. */
private const val LAYOUT_CACHE_LIMIT: Int = 6_000

/** How long a pane size must hold before it is sent to the core: a rotation passes through layouts that are not the final size. */
private const val RESIZE_SETTLE_MS: Long = 150L

/** The size of one terminal cell in pixels, and the height of a line. */
private class CellMetrics(val cellWidth: Float, val lineHeight: Float)

/** An active cell selection paired with the frozen frame snapshot it was anchored on, so live output cannot change copied text. */
private data class ActiveSelection(
    val selection: TerminalSelection,
    val frame: TerminalFrame,
)

/**
 * The terminal (SPEC §2.5): the emulator's cells drawn on a Canvas, in monospace, on the always-dark terminal colour, scrolled to the
 * last line. Each line also carries its text as a node of its own, so a screen reader moves line by line (phase 7 r6, row 13). The
 * pane is measured in cells, and [onPaneSize] receives the size, so the core is told what the viewer shows.
 *
 * @param state the screen's state; its frame is what is drawn.
 * @param onPaneSize called with the pane's size in cells whenever it changes.
 * @param modifier the modifier for the box.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TerminalOutput(
    state: AgentUiState,
    onPaneSize: (Int, Int) -> Unit,
    onPage: (forward: Boolean) -> Unit,
    onTap: () -> Unit = {},
    onTerminalClick: (Int, Int) -> Unit = { _, _ -> },
    onCopySelection: (String) -> Unit = {},
    scroll: androidx.compose.foundation.ScrollState = rememberScrollState(),
    followsBottom: Boolean = true,
    onFollowsBottomChange: (Boolean) -> Unit = {},
    modifier: Modifier,
) {
    val description = stringResource(R.string.agent_terminal_description)
    val tokens = LocalWhistlTokens.current
    val density = LocalDensity.current
    // With the keyboard open the pane is much shorter, so the text steps down instead of the TUI scrolling away: the
    // rows that fit are rows you can read at a glance (0.3.5).
    val imeVisible = WindowInsets.isImeVisible
    val fontSize = fontSizeFor(state.fontSize) * if (imeVisible) IME_FONT_SCALE else 1f
    val style = TextStyle(fontFamily = WhistlMono, fontSize = fontSize)
    val measurer = rememberTextMeasurer()
    val metrics = remember(measurer, style) {
        val probe = measurer.measure(AnnotatedString("M".repeat(CELL_PROBE_GLYPHS)), style, softWrap = false).size
        CellMetrics(cellWidth = probe.width.toFloat() / CELL_PROBE_GLYPHS, lineHeight = probe.height.toFloat())
    }
    val layouts = remember(measurer, style) { HashMap<CellRun, TextLayoutResult>() }
    // Layouts of single characters, for the runs that hold geometry: those are drawn character by character.
    val charLayouts = remember(measurer, style) { HashMap<Pair<Char, CellStyle>, TextLayoutResult>() }
    val padding = with(density) { TERMINAL_PADDING.toPx() }
    var pane by remember { mutableStateOf(IntSize.Zero) }
    val frame = state.frame
    var activeSelection by remember { mutableStateOf<ActiveSelection?>(null) }
    val displayFrame = activeSelection?.frame ?: frame
    val currentDisplayFrame by rememberUpdatedState(displayFrame)
    val currentSelection by rememberUpdatedState(activeSelection)
    val currentOnTap by rememberUpdatedState(onTap)
    val currentOnTerminalClick by rememberUpdatedState(onTerminalClick)
    val currentOnPage by rememberUpdatedState(onPage)
    val selectionColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
    // Follow the output only while the user is at the bottom: a TUI emits frames constantly (cursor, spinner), and
    // scrolling up used to be undone by the next one (0.5.5). The flag is hoisted, so a trip through Chat comes back to
    // the same reading position instead of jumping to the bottom.
    LaunchedEffect(scroll.value, scroll.maxValue) {
        val slop = with(density) { 8.dp.toPx() }
        onFollowsBottomChange(scroll.value >= scroll.maxValue - slop)
    }
    LaunchedEffect(frame, activeSelection) {
        if (followsBottom && activeSelection == null) scroll.scrollTo(scroll.maxValue)
    }
    val cols = ((pane.width - 2 * padding) / metrics.cellWidth).toInt().coerceAtLeast(1)
    val rows = ((pane.height - 2 * padding) / metrics.lineHeight).toInt().coerceAtLeast(1)
    LaunchedEffect(cols, rows, pane) {
        // A pane too small for one cell is not a size. A size still changing (a rotation, the keyboard) is sent only once it has held
        // for RESIZE_SETTLE_MS: the layout passes in between are not reported to the core.
        val holdsACell = pane.width > 2 * padding + metrics.cellWidth && pane.height > 2 * padding + metrics.lineHeight
        if (!holdsACell) return@LaunchedEffect
        delay(RESIZE_SETTLE_MS)
        onPaneSize(cols, rows)
    }
    // The layouts of the runs: a run is measured once while it is on the screen or in the history (its object is kept by the emulator).
    if (layouts.size > LAYOUT_CACHE_LIMIT) layouts.clear()
    displayFrame.lines.forEach { line ->
        line.forEach { run -> layouts.getOrPut(run) { measurer.measure(AnnotatedString(run.text), runStyle(run.style, style), softWrap = false) } }
    }
    val lineHeightDp = with(density) { metrics.lineHeight.toDp() }
    val contentHeightDp = lineHeightDp * displayFrame.lines.size
    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(tokens.terminal),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .onSizeChanged { pane = it }
                // The tag and the description sit on the viewport, before the scroll and the inner padding, so the
                // semantics bounds are the same rectangle onSizeChanged reports to the core and each line stays a direct
                // semantics child of this container (phase 7 r6, row 13).
                .testTag(AGENT_OUTPUT_TAG)
                .semantics { contentDescription = description }
                .verticalScroll(scroll)
                // Unified terminal gesture handler:
                // - Short tap: if selection is open, cancels selection without clicking the program; otherwise asks for
                //   the keyboard and, when mouse tracking is active, sends a 1-based primary click.
                // - Vertical drag before long press: pages full-screen programs (no history), or lets verticalScroll run.
                // - Long press: anchors cell selection without clicking, extends on drag, keeps selection until Copy/Cancel.
                .pointerInput(metrics, padding) {
                    val step = SCROLL_PAGE_STEP.toPx()
                    val slop = viewConfiguration.touchSlop
                    val longPressMs = viewConfiguration.longPressTimeoutMillis
                    val gridMetrics = TerminalGridMetrics(
                        cellWidth = metrics.cellWidth,
                        lineHeight = metrics.lineHeight,
                        paddingPx = padding,
                    )
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val downPos = down.position
                        var movedPastSlop = false
                        var released = false
                        var dragChange = down
                        val outcome = withTimeoutOrNull(longPressMs) {
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id }
                                if (change == null || change.isConsumed) {
                                    break
                                }
                                if (change.changedToUp()) {
                                    released = true
                                    break
                                }
                                if (!change.pressed) {
                                    break
                                }
                                if ((change.position - downPos).getDistance() > slop) {
                                    movedPastSlop = true
                                    dragChange = change
                                    break
                                }
                            }
                            Unit
                        }
                        val frameNow = currentDisplayFrame
                        val selectionNow = currentSelection
                        if (released) {
                            if (selectionNow != null) {
                                // A tap while selection is active clears selection and never clicks the program.
                                activeSelection = null
                            } else {
                                currentOnTap()
                                if (frameNow.mouseTrackingMode != MouseTrackingMode.None) {
                                    // Inside verticalScroll, downPos.y already includes scroll.value.
                                    val point = TerminalGrid.hitTestProgramGrid(
                                        x = downPos.x,
                                        y = downPos.y,
                                        scrollOffsetY = 0f,
                                        metrics = gridMetrics,
                                        frame = frameNow,
                                    )
                                    if (point != null) {
                                        currentOnTerminalClick(point.col, point.row)
                                    }
                                }
                            }
                        } else if (movedPastSlop) {
                            // A frame with no history is a full-screen program: drag pages it instead of scrolling nothing (0.7.2).
                            if (!frameNow.hasHistory && selectionNow == null) {
                                val initialDy = dragChange.position.y - downPos.y
                                var carried = when {
                                    initialDy > slop -> initialDy - slop
                                    initialDy < -slop -> initialDy + slop
                                    else -> 0f
                                }
                                dragChange.consume()
                                while (carried <= -step) {
                                    carried += step
                                    currentOnPage(true)
                                }
                                while (carried >= step) {
                                    carried -= step
                                    currentOnPage(false)
                                }
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                    if (!change.pressed) break
                                    val dy = change.positionChange().y
                                    change.consume()
                                    carried += dy
                                    while (carried <= -step) {
                                        carried += step
                                        currentOnPage(true)
                                    }
                                    while (carried >= step) {
                                        carried -= step
                                        currentOnPage(false)
                                    }
                                }
                            }
                        } else if (outcome == null) {
                            val anchor = TerminalGrid.hitTestCell(
                                x = downPos.x,
                                y = downPos.y,
                                scrollOffsetY = 0f,
                                metrics = gridMetrics,
                                frame = frameNow,
                            )
                            if (anchor != null) {
                                var lastFocus = anchor
                                activeSelection = ActiveSelection(TerminalSelection(anchor, anchor), frameNow)
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                    change.consume()
                                    val focus = TerminalGrid.clampCell(
                                        x = change.position.x,
                                        y = change.position.y,
                                        scrollOffsetY = 0f,
                                        metrics = gridMetrics,
                                        frame = frameNow,
                                    )
                                    if (focus != null && focus != lastFocus) {
                                        lastFocus = focus
                                        activeSelection = ActiveSelection(TerminalSelection(anchor, focus), frameNow)
                                    }
                                    if (!change.pressed) break
                                }
                            }
                        }
                    }
                }
                .padding(TERMINAL_PADDING),
        ) {
            Canvas(Modifier.fillMaxWidth().height(contentHeightDp)) {
                val top = scroll.value.toFloat() - padding
                val bottom = top + pane.height
                val currentSelectionRange = activeSelection?.selection
                displayFrame.lines.forEachIndexed { index, line ->
                    val y = index * metrics.lineHeight
                    if (y + metrics.lineHeight < top || y > bottom) return@forEachIndexed
                    line.forEach { run ->
                        drawRun(run, y, metrics, layouts, charLayouts, measurer, style, tokens.terminal)
                    }
                    currentSelectionRange?.columnsOn(index, displayFrame.cols)?.let { range ->
                        drawRect(
                            color = selectionColor,
                            topLeft = Offset(range.first * metrics.cellWidth, y),
                            size = Size((range.last - range.first + 1) * metrics.cellWidth, metrics.lineHeight),
                        )
                    }
                }
            }
            Column(Modifier.fillMaxWidth()) {
                displayFrame.lines.forEach { line ->
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(lineHeightDp)
                            .semantics { text = AnnotatedString(line.joinToString("") { it.text }) },
                    )
                }
            }
        }
        val currentActiveSelection = activeSelection
        if (currentActiveSelection != null) {
            TerminalSelectionBar(
                onCopy = {
                    val text = currentActiveSelection.selection.extractText(currentActiveSelection.frame)
                    onCopySelection(text)
                    activeSelection = null
                },
                onCancel = { activeSelection = null },
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(8.dp),
            )
        }
    }
}

/**
 * Floating Copy / Cancel bar shown over the terminal viewport while a long-press selection is active (SPEC §2.5).
 */
@Composable
private fun TerminalSelectionBar(
    onCopy: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.testTag(AGENT_SELECTION_BAR_TAG),
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        tonalElevation = 4.dp,
        shadowElevation = 4.dp,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(
                onClick = onCopy,
                modifier = Modifier
                    .heightIn(min = MinTouchTarget)
                    .testTag(AGENT_SELECTION_COPY_TAG),
            ) {
                Text(stringResource(R.string.agent_selection_copy))
            }
            TextButton(
                onClick = onCancel,
                modifier = Modifier
                    .heightIn(min = MinTouchTarget)
                    .testTag(AGENT_SELECTION_CANCEL_TAG),
            ) {
                Text(stringResource(R.string.common_cancel))
            }
        }
    }
}

/**
 * Draws one run at its place on a line: its background where it has one, then its glyphs. The cursor is a block in the text colour,
 * and an inverse run swaps its colours.
 */
private fun DrawScope.drawRun(
    run: CellRun,
    y: Float,
    metrics: CellMetrics,
    layouts: Map<CellRun, TextLayoutResult>,
    charLayouts: MutableMap<Pair<Char, CellStyle>, TextLayoutResult>,
    measurer: TextMeasurer,
    style: TextStyle,
    terminal: Color,
) {
    val colours = runColours(run, terminal)
    val left = run.col * metrics.cellWidth
    val width = run.cells * metrics.cellWidth
    colours.background?.let { drawRect(it, Offset(left, y), Size(width, metrics.lineHeight)) }
    val layout = layouts[run] ?: return
    if (run.text.none { TerminalGlyphs.glyphFor(it) != null }) {
        drawText(layout, color = colours.foreground, topLeft = Offset(left, y))
        return
    }
    // A run that holds block or box glyphs is drawn cell by cell: the geometry as shapes, every character from its own
    // layout inside its own cell. Drawing from the run's layout would offset each character that follows a geometric
    // glyph by that glyph's fallback advance, which is exactly the misalignment this fixes (0.3.1, opencode's banner).
    if (charLayouts.size > LAYOUT_CACHE_LIMIT) charLayouts.clear()
    run.text.forEachIndexed { index, ch ->
        val cellLeft = left + index * metrics.cellWidth
        val glyph = TerminalGlyphs.glyphFor(ch)
        if (glyph != null) {
            drawGlyph(glyph, ch, cellLeft, y, metrics, colours.foreground)
        } else {
            val charLayout = charLayouts.getOrPut(ch to run.style) {
                measurer.measure(AnnotatedString(ch.toString()), runStyle(run.style, style), softWrap = false)
            }
            clipRect(cellLeft, y, cellLeft + metrics.cellWidth, y + metrics.lineHeight) {
                drawText(charLayout, color = colours.foreground, topLeft = Offset(cellLeft, y))
            }
        }
    }
}

/** Draws one geometric glyph, in cell fractions, inside its cell. Shade blocks keep their alpha. */
private fun DrawScope.drawGlyph(
    glyph: TerminalGlyphs.Glyph,
    ch: Char,
    left: Float,
    top: Float,
    metrics: CellMetrics,
    colour: Color,
) {
    val w = metrics.cellWidth
    val h = metrics.lineHeight
    val shade = TerminalGlyphs.shadeAlphaFor(ch)
    val ink = if (shade == null) colour else colour.copy(alpha = colour.alpha * shade)
    glyph.filled.forEach { part ->
        drawRect(
            ink,
            Offset(left + part.left * w, top + part.top * h),
            Size((part.right - part.left) * w, (part.bottom - part.top) * h),
        )
    }
    val lightThickness = max(1f, w * 0.08f)
    glyph.strokes.forEach { line ->
        // A heavy line is drawn thicker than a light one, so a heavy frame still reads as heavy.
        val thickness = if (line.heavy) lightThickness * HEAVY_STROKE_FACTOR else lightThickness
        val shiftX = if (line.double && line.fromX == line.toX) w * 0.18f else 0f
        val shiftY = if (line.double && line.fromY == line.toY) w * 0.18f else 0f
        val shift = if (line.double) listOf(-1f, 1f) else listOf(1f)
        shift.forEach { side ->
            drawLine(
                ink,
                Offset(left + line.fromX * w - side * shiftX, top + line.fromY * h - side * shiftY),
                Offset(left + line.toX * w - side * shiftX, top + line.toY * h - side * shiftY),
                strokeWidth = thickness,
            )
        }
    }
}

/** The colours a run is drawn in: its foreground, and its background when it has one. */
private class RunColours(val foreground: Color, val background: Color?)

/**
 * The colours of a run. A default colour is the theme's: the text colour for the foreground, and no background. Inverse swaps the two
 * (a default takes the other default); the cursor is drawn as a block in the text colour, with the terminal colour on it.
 */
private fun runColours(run: CellRun, terminal: Color): RunColours {
    val style = run.style
    val foregroundOwn = style.fg.colourOrNull()
    val backgroundOwn = style.bg.colourOrNull()
    var foreground = foregroundOwn ?: WhistlTerminalText
    var background = backgroundOwn
    if (style.inverse) {
        foreground = backgroundOwn ?: terminal
        background = foregroundOwn ?: WhistlTerminalText
    }
    if (run.cursor) {
        foreground = terminal
        background = WhistlTerminalText
    }
    if (style.dim) foreground = foreground.copy(alpha = DIM_ALPHA)
    return RunColours(foreground, background)
}

/** The text style of one run: the monospace style with its weight, slant and decorations. */
private fun runStyle(style: CellStyle, base: TextStyle): TextStyle = base.merge(
    TextStyle(
        fontWeight = if (style.bold) FontWeight.Bold else null,
        fontStyle = if (style.italic) FontStyle.Italic else null,
        textDecoration = decorationOf(style),
    ),
)

/** The text decoration of a style: underline, strike-through, both, or none. */
private fun decorationOf(style: CellStyle): TextDecoration? = when {
    style.underline && style.strike -> TextDecoration.combine(listOf(TextDecoration.Underline, TextDecoration.LineThrough))
    style.underline -> TextDecoration.Underline
    style.strike -> TextDecoration.LineThrough
    else -> null
}

/** The colour of a cell colour, or `null` for the terminal's default, which the caller supplies. */
private fun CellColor.colourOrNull(): Color? = when (this) {
    CellColor.Default -> null
    is CellColor.Rgb -> Color(0xFF000000L or value.toLong())
}

/**
 * The colour of the status bar for a status label (0.7.1): the same colours the dots use, so the bar and the dot agree.
 *
 * @param label what the agent is doing.
 * @param tokens the theme's extra colours.
 * @return the bar's background colour.
 */
private fun statusBarColor(label: AgentStatusLabel, tokens: WhistlTokens): Color = when (label) {
    AgentStatusLabel.Working -> tokens.working
    AgentStatusLabel.NeedsYou -> tokens.blocked
    AgentStatusLabel.Done -> tokens.done
    AgentStatusLabel.Idle -> tokens.idle
    AgentStatusLabel.Offline -> tokens.idle
    AgentStatusLabel.Finished -> tokens.idle
    AgentStatusLabel.Error -> tokens.blocked
    AgentStatusLabel.Plain -> tokens.idle
}

/** How long a message stays in the status bar before the status comes back (0.5.8). */
private const val FLASH_MS: Long = 2_000L

/** How long the once-only tip about holding Send stays: long enough to read and use (0.6.3). */
private const val TIP_MS: Long = 8_000L

/** The words for a notice, shown in the status bar (0.5.8). Short, so the message on the right stays whole. */
@Composable
private fun noticeText(notice: AgentNotice): String = when (notice) {
    AgentNotice.Offline -> stringResource(R.string.agent_notice_offline)
    AgentNotice.Gone -> stringResource(R.string.agent_notice_gone)
    AgentNotice.Finished -> stringResource(R.string.agent_notice_finished)
    AgentNotice.NotTypable -> stringResource(R.string.agent_notice_not_typable)
    AgentNotice.HoldToSendKeys -> stringResource(R.string.agent_notice_hold_to_send_keys)
    AgentNotice.Blocked -> stringResource(R.string.agent_notice_blocked)
    AgentNotice.Refused -> stringResource(R.string.agent_notice_refused)
    AgentNotice.OpenCodeNeedsMessage -> stringResource(R.string.agent_notice_opencode_needs_message)
}

/**
 * The full sentence a notice stands for, for TalkBack (0.7.1): the bar shows a short notice to keep the row readable, and
 * the screen reader still gets the whole instruction.
 *
 * @param notice what happened to the agent.
 * @param machineName the machine the agent runs on, named in the offline notice.
 * @return the sentence, or null for a notice that is already short enough.
 */
@Composable
private fun noticeA11yText(notice: AgentNotice, machineName: String): String? = when (notice) {
    AgentNotice.Offline -> stringResource(R.string.agent_notice_offline_a11y, machineName)
    AgentNotice.Finished -> stringResource(R.string.agent_notice_finished_a11y)
    else -> null
}

/**
 * The one-line status bar, on the accent colour: `[machine] space · agent`, and on the right either the status or, for a
 * moment, what was just sent or refused (0.5.8). A message used to have a line of its own above the keys, which cost a
 * row of terminal all the time to show something for a second.
 *
 * The message on the right never truncates: it keeps its whole width, and the place on the left is what ellipsises when
 * the row runs out of room (SPEC §2.5). The status lives here only; the header carries no status of its own.
 */
@Composable
private fun StatusBar(state: AgentUiState) {
    val flash = remember { mutableStateOf<String?>(null) }
    val ctrlHint = stringResource(R.string.agent_ctrl_on)
    val sentHint = state.lastKey?.let { key -> stringResource(R.string.agent_key_sent, sentKeyText(key)) }
    val noticeHint = state.notice?.let { notice -> noticeText(notice) }
    val noticeA11y = state.notice?.let { notice -> noticeA11yText(notice, state.machineName) }
    val modelHint = state.model.flash?.let { flash -> modelFlashText(flash) }
    val message = noticeHint ?: modelHint ?: sentHint
    LaunchedEffect(message, state.ctrlArmed) {
        flash.value = if (state.ctrlArmed) ctrlHint else message
        if (message != null && !state.ctrlArmed) {
            // The hint about holding Send is the only thing the user cannot see anywhere else: it stays long enough to
            // read and act on (0.6.3).
            delay(if (state.notice == AgentNotice.HoldToSendKeys) TIP_MS else FLASH_MS)
            flash.value = null
        }
    }
    // The bar is the agent's state at a glance: teal while it works, amber when it waits for you, green when it is done,
    // grey when it is idle or offline (0.7.1).
    val container = statusBarColor(state.statusLabel, LocalWhistlTokens.current)
    val content = MaterialTheme.colorScheme.surface
    val shown = flash.value ?: stringResource(statusLabelRes(state.statusLabel))
    // The short notice stands for a longer sentence: TalkBack reads the whole of it, but only while the notice is what
    // the bar shows and Ctrl is not taking the right side.
    val a11y = if (!state.ctrlArmed && shown == noticeHint) noticeA11y else null
    val a11yModifier = a11y?.let { text -> Modifier.semantics { contentDescription = text } } ?: Modifier
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(container)
            .heightIn(min = 28.dp)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(
                R.string.agent_bar_place,
                state.machineName,
                state.spaceName ?: stringResource(R.string.common_no_space),
                state.name,
            ),
            style = MaterialTheme.typography.labelMedium,
            fontFamily = WhistlMono,
            color = content,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            // The place is the part that gives way; the message on the right keeps its whole width.
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(12.dp))
        Text(
            text = shown,
            style = MaterialTheme.typography.labelMedium,
            fontFamily = WhistlMono,
            color = content,
            textAlign = TextAlign.End,
            softWrap = false,
            maxLines = 1,
            modifier = a11yModifier,
        )
    }
}

/** The words for a model status-bar flash (SPEC §2.5). */
@Composable
private fun modelFlashText(flash: ModelFlash): String = when (flash) {
    is ModelFlash.PickerOpened -> stringResource(R.string.agent_model_flash_opened, flash.command)
    is ModelFlash.ModelSet -> stringResource(R.string.agent_model_flash_set, flash.label)
    is ModelFlash.EffortSet -> stringResource(
        R.string.agent_model_flash_effort,
        effortDisplayLabel(flash.label),
    )
}

/** The test tag of the chat transcript list. */
const val AGENT_CHAT_TAG: String = "agent-chat"

/** The test tag of the chat surface: the fixed banners and the list inside it. */
const val AGENT_CHAT_SURFACE_TAG: String = "agent-chat-surface"

/** The test tag of the floating button that scrolls to the bottom of the chat list. */
const val AGENT_CHAT_TO_BOTTOM_TAG: String = "agent-chat-to-bottom"

/** The test tag of the fixed strip that pins a user prompt above the chat list. */
const val AGENT_CHAT_PINNED_TAG: String = "agent-chat-pinned"

/** The test tag of a turn's change summary. */
const val AGENT_CHAT_CHANGES_TAG: String = "agent-chat-changes"

/** The test tag of the transient "new session" notice. */
const val AGENT_CHAT_NOTICE_TAG: String = "agent-chat-notice"

/** The vertical rhythm between chat rows. */
private val CHAT_GAP: Dp = 10.dp

/** The banner spacing and card radius of the chat surface. */
private val CHAT_CARD_RADIUS: Dp = 12.dp

/** Visual diameter of the floating to-bottom button; its touch target remains [MinTouchTarget]. */
private val CHAT_TO_BOTTOM_SIZE: Dp = 38.dp

/** Maximum number of items animated smoothly at the tail when jumping to the bottom. */
private const val FAST_SCROLL_NEAR_TAIL_ITEMS: Int = 6

/** How long the list rests, in milliseconds, before the next scroll counts as a new gesture and not as the same fling. */
private const val GESTURE_GAP_MS: Long = 100L

/** Duration in milliseconds for the final pixel-tail animation into the bottom edge. */
private const val FAST_SCROLL_TAIL_MS: Int = 150

/**
 * Resolves which user turn to pin in the fixed strip above the chat list (SPEC §2.5).
 *
 * When the list is at the bottom (or has no layout yet), the last user turn in the window is shown.
 * When scrolled up, the highest-index user turn at or above [firstVisibleIndex] is shown, falling back to the first user turn if the viewport top is above every user turn.
 *
 * @param userTurns `(rowIndex, ChatItem.User)` pairs in ascending `rowIndex` order.
 * @param firstVisibleIndex `LazyListState.firstVisibleItemIndex` when layout has items, or `null`.
 * @param atBottom whether the list is currently at the tail (`followForced || (!canScrollForward && !pinnedFocus)`).
 */
internal fun resolvePinnedUser(
    userTurns: List<Pair<Int, ChatItem.User>>,
    firstVisibleIndex: Int?,
    atBottom: Boolean,
): ChatItem.User? {
    if (userTurns.isEmpty()) return null
    if (atBottom || firstVisibleIndex == null) return userTurns.last().second
    return (userTurns.lastOrNull { it.first <= firstVisibleIndex } ?: userTurns.first()).second
}

/**
 * The chat surface (SPEC §2.5): the normalized transcript, newest at the bottom. It follows new messages only while the
 * user is at the bottom; scrolling up keeps the reading position while messages append. Earlier pages load by themselves as
 * the top gets near, and what is being read stays in place; a history window loads newer pages the same way. Consecutive
 * tool calls and thoughts share one row that opens on a tap. The status banner sits above the list, not in it, so a user at the bottom still sees
 * a failure and its Retry (V9). A fixed strip above the list pins the most recent user prompt at or above the top of the
 * viewport (showing the last prompt while at the tail and falling back to the first prompt when scrolled above it):
 * tapping it scrolls that prompt to the top and stops following new messages until the user scrolls back to the bottom,
 * so an agent reply cannot pull the reading position away. When scrolled away from the bottom or in a detached history
 * window (V10), a small floating circular button in the bottom-right corner smoothly and rapidly scrolls back to the tail
 * and restores following.
 *
 * @param state the chat window and its availability.
 * @param onLoadEarlier loads one bounded page before the oldest loaded message, forgetting a previous failure. It is told
 *   whether the user asked for the page, with a scroll or Retry, or it only fills the screen.
 * @param onLoadLater loads one bounded page after the newest message of a detached window.
 * @param onSeekPrompt opens the window at a prompt that is not loaded.
 * @param onCancelSeek gives up that jump, or dismisses its failure.
 * @param onOutlineOpen reports whether the list of prompts is showing, so the session is scanned only then.
 * @param onRetry retries a failed read.
 * @param onJumpToLatest drops the history window and follows the tail again.
 * @param modifier the modifier for the surface.
 * @param listState the list scroll state, hoisted so a test can assert the visible window.
 */
@Composable
internal fun ChatTranscript(
    state: ChatUiState,
    onLoadEarlier: (Boolean) -> Unit,
    onRetry: () -> Unit,
    onJumpToLatest: () -> Unit,
    modifier: Modifier = Modifier,
    canAnswerQuestions: Boolean = false,
    onAnswerQuestion: (Long, Int) -> Unit = { _, _ -> },
    onCancelQuestion: (Long) -> Unit = {},
    onReadingTail: (Boolean) -> Unit = {},
    listState: LazyListState = rememberLazyListState(),
    onLoadLater: () -> Unit = {},
    onSeekPrompt: (Long) -> Unit = {},
    onCancelSeek: () -> Unit = {},
    onOutlineOpen: (Boolean) -> Unit = {},
) {
    var followsBottom by remember { mutableStateOf(true) }
    var outlineOpen by remember { mutableStateOf(false) }
    val currentOnReadingTail by rememberUpdatedState(onReadingTail)
    val currentOnLoadEarlier by rememberUpdatedState(onLoadEarlier)
    val currentOnLoadLater by rememberUpdatedState(onLoadLater)
    val currentOnOutlineOpen by rememberUpdatedState(onOutlineOpen)
    val currentState by rememberUpdatedState(state)
    // A pin jump parks the viewport at the prompt, which may still show the tail of a short conversation. Following is
    // suspended until a real scroll by the user settles at the true end; otherwise the next reply would silently restore it.
    var followSuspended by remember { mutableStateOf(false) }
    var userScrolled by remember { mutableStateOf(false) }
    // How many of the screen's own scrolls are running. Any other scroll is the user's: a drag, a fling, a key or an
    // accessibility action.
    var ownScrolls by remember { mutableIntStateOf(0) }
    var pinnedTargetId by remember { mutableStateOf<Long?>(null) }
    // The prompt a jump outside the window asked for, until the window that holds it arrives.
    var requestedPrompt by remember { mutableStateOf<Long?>(null) }
    // Jump to latest is explicit: keep following until the list really reaches the tail, even if the click's own layout
    // pass (removing the pin's room) would otherwise report that the viewport is no longer at the bottom.
    var followForced by remember { mutableStateOf(false) }
    // Extra room below the last item while the pin is focused, so a prompt near the tail can still reach the top edge
    // of the viewport. The room exists only after the tap, never in the arrival layout.
    var pinnedFocus by remember { mutableStateOf(false) }
    var listViewportHeight by remember { mutableStateOf(0) }
    var localAnswering by remember { mutableStateOf(emptySet<Long>()) }
    val scope = rememberCoroutineScope()
    var toBottomJob by remember { mutableStateOf<Job?>(null) }
    val pages = remember { ChatPageBudget() }
    val openGroups = remember { ChatExpansion() }
    val openItems = remember { ChatExpansion() }
    val activeQuestion = remember(state.items) { activeQuestionId(state.items) }
    val statusRow = state.availability != ChatAvailability.Ready
    // The view model groups the window it publishes; a list from anywhere else is grouped here.
    val blocks = remember(state.items, state.blocks) {
        state.blocks?.takeIf { it.items === state.items } ?: chatBlocks(state.items)
    }
    val rows = remember(blocks, openGroups.open) { chatRows(blocks, openGroups.open) }
    val currentRows by rememberUpdatedState(rows)
    val userTurns = remember(rows) {
        rows.mapIndexedNotNull { index, row -> ((row as? ChatRow.Item)?.item as? ChatItem.User)?.let { index to it } }
    }
    val pinnedUser by remember(userTurns, listState) {
        derivedStateOf {
            val firstVisible = if (listState.layoutInfo.totalItemsCount > 0) {
                listState.firstVisibleItemIndex
            } else {
                null
            }
            val atBottom = followForced || (!listState.canScrollForward && !pinnedFocus)
            resolvePinnedUser(userTurns = userTurns, firstVisibleIndex = firstVisible, atBottom = atBottom)
        }
    }
    val showToBottom by remember(state.items.isNotEmpty(), state.detached, listState) {
        derivedStateOf { state.detached || (state.items.isNotEmpty() && listState.canScrollForward) }
    }
    val ownScroll: suspend (suspend () -> Unit) -> Unit = { scroll ->
        ownScrolls++
        try {
            scroll()
        } finally {
            ownScrolls--
        }
    }

    // Before the layout that shows changed rows, so what is being read never appears elsewhere, not even for a frame.
    val laidOut = remember { ChatRowsHolder() }
    SideEffect {
        val before = laidOut.rows
        laidOut.rows = rows
        if (before === rows || before.isEmpty()) return@SideEffect
        val arrived = requestedPrompt?.let { rows.indexOfItem(it) } ?: -1
        when {
            arrived >= 0 -> listState.requestScrollToItem(arrived)
            followForced || pinnedTargetId != null -> Unit
            else -> chatAnchor(
                before = before,
                after = rows,
                first = listState.firstVisibleItemIndex,
                offset = listState.firstVisibleItemScrollOffset,
                visible = listState.layoutInfo.visibleItemsInfo.map { it.index to it.offset },
            )?.let { listState.requestScrollToItem(it.index, it.scrollOffset) }
        }
    }

    LaunchedEffect(listState) {
        // The room below a focused pin is one viewport, so the last prompt can always reach the top edge. The value is
        // sampled outside composition so scrolling does not recompose the whole chat.
        snapshotFlow { listState.layoutInfo.viewportSize.height }.collect { listViewportHeight = it }
    }

    // Only the user's own scroll arms following again; a programmatic jump never counts as one. It also ends the pin's
    // extra room, so the list returns to its normal content length as soon as the user takes over.
    val onUserScroll = {
        toBottomJob?.cancel()
        toBottomJob = null
        userScrolled = true
        pinnedFocus = false
        followForced = false
        // A request nothing is working on must not catch a page that happens to hold its prompt.
        if (currentState.seekingPrompt != requestedPrompt) requestedPrompt = null
    }
    // A drag and the fling it ends in are one gesture, though the list reports a stop between them.
    var dragged by remember { mutableStateOf(false) }
    LaunchedEffect(listState) {
        listState.interactionSource.interactions.collect { interaction ->
            if (interaction is DragInteraction.Start) {
                dragged = true
                onUserScroll()
                pages.rest()
            }
        }
    }
    // The movement asked for, not what the list could do with it: a window that fits the screen cannot move, and the drag
    // still says which way to load. The screen's own scrolls do not pass here.
    val touchSlop = LocalViewConfiguration.current.touchSlop
    val pageWay = remember(pages, touchSlop) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                pages.move(available.y, touchSlop)
                return Offset.Zero
            }
        }
    }
    // A new conversation must open following its tail, even if the previous session was left pinned. An emptied window
    // (OpenCode `/new`) and the session notice both announce that boundary.
    LaunchedEffect(state.items.isEmpty(), state.sessionNotice) {
        if (state.items.isEmpty() || state.sessionNotice) {
            toBottomJob?.cancel()
            toBottomJob = null
            followsBottom = true
            followSuspended = false
            userScrolled = false
            pinnedTargetId = null
            requestedPrompt = null
            pinnedFocus = false
            followForced = false
            pages.reset()
            openGroups.clear()
            openItems.clear()
        }
    }
    LaunchedEffect(listState) {
        var wasScrolling = false
        val onViewport: (ChatViewportSample) -> Unit = sample@{ viewport ->
            if (viewport.scrolling && !wasScrolling) onUserScroll()
            wasScrolling = viewport.scrolling
            // Jump to latest is explicit: skip viewport tracking while followForced is active so a detached layout
            // pass (or removing the pin's room) does not clear it before the live window scrolls to the tail.
            if (followForced) return@sample
            val last = viewport.lastVisibleIndex ?: return@sample
            // The end of a history window is not the tail: following from it would skip the page that arrives next.
            val atBottom = last >= viewport.totalItems - 1 && !currentState.detached
            if (followSuspended) {
                // The pin's own layout must not re-arm follow. Only the scroll that just ended authorizes a resume, and
                // only when the list is truly at the end -- a long reply half below the footer is not the end.
                if (!viewport.scrolling && userScrolled) {
                    userScrolled = false
                    if (!viewport.canScrollForward && !currentState.detached) {
                        followSuspended = false
                        followsBottom = true
                        pinnedFocus = false
                    }
                }
            } else if (userScrolled || viewport.scrolling) {
                // Only a real user scroll (drag or accessibility scroll) may disengage tail following; a layout pass
                // that grows totalItemsCount (e.g. a batch arriving after returning from background) must keep
                // followsBottom intact so the auto-scroll effect lands on the new tail.
                followsBottom = atBottom
                if (!viewport.scrolling) userScrolled = false
            }
        }
        snapshotFlow {
            ChatViewportSample(
                lastVisibleIndex = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index,
                totalItems = listState.layoutInfo.totalItemsCount,
                scrolling = listState.isScrollInProgress && ownScrolls == 0,
                canScrollForward = listState.canScrollForward,
            )
        }.collectLatest { viewport ->
            onViewport(viewport)
            if (!viewport.scrolling) {
                if (dragged) delay(GESTURE_GAP_MS)
                dragged = false
                pages.rest()
            }
        }
    }
    // A history window that reached the end of the transcript is live again. Its reader follows only from the very end.
    LaunchedEffect(state.detached) {
        if (state.detached) {
            if (!followForced) followsBottom = false
        } else if (!followsBottom) {
            withFrameNanos { }
            if (!listState.canScrollForward && !pinnedFocus) {
                followSuspended = false
                followsBottom = true
            }
        }
    }
    // Follow new messages only while the user is at the bottom. `Int.MAX_VALUE` lands on the end of the last item, so a
    // reply that grows or a tool output that arrives keeps its newest line visible, not only the item's top (V11).
    // A paced reveal grows the newest reply without changing the items, so each step is followed as well. Opening a group
    // changes only the rows, and must not scroll its header away.
    LaunchedEffect(state.items, state.detached, state.reveal?.shown) {
        val jumping = requestedPrompt?.let { rows.indexOfItem(it) >= 0 } == true
        if (rows.isNotEmpty() && (followsBottom || followForced) && !state.detached && !jumping) {
            toBottomJob?.cancel()
            toBottomJob = null
            ownScroll { listState.scrollToItem(rows.lastIndex, Int.MAX_VALUE) }
            if (followForced) {
                followForced = false
                followsBottom = true
            }
        }
    }
    // The tap records the prompt's id rather than an index, so a page that lands between the tap and this effect cannot
    // scroll to the wrong row.
    LaunchedEffect(rows, pinnedTargetId) {
        val targetId = pinnedTargetId ?: return@LaunchedEffect
        val index = rows.indexOfItem(targetId)
        if (index >= 0) {
            ownScroll { listState.scrollToItem(index, 0) }
            pinnedTargetId = null
        }
    }

    // The view model paces the newest reply only while the reader follows the tail; reading above freezes it.
    val readingTail = followsBottom && !followSuspended && !state.detached
    LaunchedEffect(readingTail) { currentOnReadingTail(readingTail) }

    // The one way to jump to a prompt: the pinned strip and the prompt outline both park the viewport at that turn and
    // suspend following until the user scrolls back to the tail.
    val jumpToPrompt: (Long) -> Unit = { id ->
        toBottomJob?.cancel()
        toBottomJob = null
        followsBottom = false
        followSuspended = true
        userScrolled = false
        pinnedFocus = true
        followForced = false
        requestedPrompt = null
        pages.hold()
        pinnedTargetId = id
    }
    LaunchedEffect(rows, requestedPrompt) {
        val id = requestedPrompt ?: return@LaunchedEffect
        if (rows.indexOfItem(id) >= 0) {
            outlineOpen = false
            jumpToPrompt(id)
        }
    }

    // Pages load by themselves near the edge the user moves to, one at a time. Each published page changes the items and
    // looks again, after the layout that placed it, so a short page chains into the next until the edge is far or the
    // budget ends.
    val canPage = (state.availability == ChatAvailability.Ready || state.availability == ChatAvailability.Finished) &&
        !state.sessionNotice && state.seekingPrompt == null && !state.loadingEarlier && !state.loadingLater
    val nearTop by remember(listState) {
        derivedStateOf { listState.layoutInfo.viewportsBefore() <= CHAT_PAGE_AHEAD_VIEWPORTS }
    }
    val nearEnd by remember(listState) {
        derivedStateOf { listState.layoutInfo.viewportsAfter() <= CHAT_PAGE_AHEAD_VIEWPORTS }
    }
    val wantsEarlier = canPage && nearTop && state.hasEarlier && !state.earlierFailed && pages.way != ChatPageWay.Later
    LaunchedEffect(wantsEarlier, pages.gestures, state.items) {
        if (!wantsEarlier) return@LaunchedEffect
        withFrameNanos { }
        if (listState.layoutInfo.viewportsBefore() <= CHAT_PAGE_AHEAD_VIEWPORTS && pages.takeEarlier()) {
            currentOnLoadEarlier(pages.way != null)
        }
    }
    val wantsLater = canPage && nearEnd && state.detached && !state.laterFailed && pages.way == ChatPageWay.Later
    LaunchedEffect(wantsLater, pages.gestures, state.items) {
        if (!wantsLater) return@LaunchedEffect
        withFrameNanos { }
        if (listState.layoutInfo.viewportsAfter() <= CHAT_PAGE_AHEAD_VIEWPORTS && pages.takeLater()) currentOnLoadLater()
    }
    // A gesture is over once the list rests, no page is in flight and none is needed. What it left must not be spent when
    // the live window changes later: that page would count as asked for, and leave the tail. The wait covers the moment
    // between a request, or a page that landed, and the state and layout that show it.
    val gestureOver = pages.chaining && !state.loadingEarlier && !state.loadingLater && !wantsEarlier && !wantsLater
    LaunchedEffect(gestureOver) {
        if (!gestureOver) return@LaunchedEffect
        delay(GESTURE_GAP_MS)
        pages.hold()
    }

    val currentPinned = pinnedUser
    val fromStart = !state.hasEarlier
    val loadedPrompts = userTurns.size
    val outlineShown = state.hasEarlier || state.detached ||
        maxOf(loadedPrompts, state.promptIndex?.prompts?.size ?: 0) >= PROMPT_OUTLINE_MIN_PROMPTS
    LaunchedEffect(outlineShown) { if (!outlineShown) outlineOpen = false }
    DisposableEffect(outlineOpen) {
        val open = outlineOpen
        if (open) currentOnOutlineOpen(true)
        onDispose { if (open) currentOnOutlineOpen(false) }
    }
    val seek: (Long) -> Unit = { id ->
        requestedPrompt = id
        onSeekPrompt(id)
    }
    val retrySeek: (() -> Unit)? = requestedPrompt?.let { id -> { seek(id) } }
    val cancelSeek = {
        requestedPrompt = null
        onCancelSeek()
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .testTag(AGENT_CHAT_SURFACE_TAG),
    ) {
        Column(Modifier.fillMaxSize()) {
            val topRow = currentPinned != null || outlineShown
            if (topRow) {
                Row(
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (currentPinned != null) {
                        PinnedUserMessage(
                            text = currentPinned.text,
                            onClick = { jumpToPrompt(currentPinned.id) },
                            modifier = Modifier.weight(1f),
                        )
                    } else {
                        Spacer(Modifier.weight(1f))
                    }
                    if (outlineShown) {
                        PromptOutlineButton(
                            // Only a window with the whole session knows how many prompts there are.
                            description = if (fromStart && !state.detached) {
                                pluralStringResource(R.plurals.agent_chat_outline_open, loadedPrompts, loadedPrompts)
                            } else {
                                stringResource(R.string.agent_chat_outline_all)
                            },
                            open = outlineOpen,
                            onOpen = { outlineOpen = true },
                        )
                    }
                }
            }
            if (statusRow) {
                ChatStatusBanner(
                    state = state,
                    onRetry = onRetry,
                    modifier = Modifier.padding(
                        start = 16.dp,
                        end = 16.dp,
                        top = if (topRow) 6.dp else 12.dp,
                    ),
                )
            }
            if (state.sessionNotice) {
                SessionNotice(
                    modifier = Modifier.padding(
                        start = 16.dp,
                        end = 16.dp,
                        top = when {
                            statusRow -> 6.dp
                            topRow -> 6.dp
                            else -> 12.dp
                        },
                    ),
                )
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .nestedScroll(pageWay)
                        .testTag(AGENT_CHAT_TAG),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(CHAT_GAP),
                ) {
                    items(rows, key = { it.key }) { row ->
                        when (row) {
                            is ChatRow.Group -> ToolGroupRow(row.group, row.open, onToggle = { openGroups.toggle(row.group) })
                            is ChatRow.Item -> when (val item = row.item) {
                                is ChatItem.Question -> {
                                    val answering = item.id in state.answeringQuestionIds || item.id in localAnswering
                                    val interactive = canAnswerQuestions && item.id == activeQuestion && !answering
                                    QuestionRow(
                                        item = item,
                                        interactive = interactive,
                                        answering = answering,
                                        onSelectOption = { index ->
                                            if (interactive && item.id !in localAnswering) {
                                                localAnswering = localAnswering + item.id
                                                onAnswerQuestion(item.id, index)
                                            }
                                        },
                                        onCancel = {
                                            if (interactive && item.id !in localAnswering) {
                                                localAnswering = localAnswering + item.id
                                                onCancelQuestion(item.id)
                                            }
                                        },
                                    )
                                }

                                else -> Box(if (row.member) Modifier.groupMember(CHAT_GAP) else Modifier) {
                                    ChatItemRow(
                                        item = item,
                                        revealed = state.reveal?.takeIf { it.itemId == item.id }?.visible,
                                        expansion = openItems,
                                    )
                                }
                            }
                        }
                    }
                    if (state.availability == ChatAvailability.Ready && state.items.isEmpty() && !state.hasEarlier) {
                        item(key = "chat-empty") {
                            Text(
                                text = stringResource(R.string.agent_chat_empty),
                                style = MaterialTheme.typography.bodyMedium,
                                color = LocalWhistlTokens.current.muted,
                            )
                        }
                    }
                    if (pinnedFocus) {
                        // Pin navigation only: the viewport-sized room lets scrollToItem place the last prompt at the top
                        // even when little content follows it. It disappears as soon as the user drags or jumps away.
                        item(key = "chat-pin-room") {
                            val room = with(LocalDensity.current) {
                                if (listViewportHeight > 0) listViewportHeight.toDp() else 480.dp
                            }
                            Spacer(Modifier.height(room))
                        }
                    }
                }
                val seeking = state.seekingPrompt != null || state.seekFailed
                if (seeking && !outlineOpen) {
                    ChatSeekNotice(
                        failed = state.seekFailed,
                        onRetry = retrySeek,
                        onCancel = cancelSeek,
                        modifier = Modifier.align(Alignment.TopCenter).padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                } else if (state.loadingEarlier || state.earlierFailed) {
                    ChatPageNotice(
                        loading = state.loadingEarlier,
                        text = stringResource(R.string.agent_chat_loading_earlier),
                        retryDescription = stringResource(R.string.agent_chat_retry_earlier),
                        onRetry = {
                            pages.retry(ChatPageWay.Earlier)
                            onLoadEarlier(true)
                        },
                        modifier = Modifier.align(Alignment.TopCenter).padding(top = 8.dp).testTag(AGENT_CHAT_EARLIER_TAG),
                    )
                }
                if (state.loadingLater || state.laterFailed) {
                    ChatPageNotice(
                        loading = state.loadingLater,
                        text = stringResource(R.string.agent_chat_loading_later),
                        retryDescription = stringResource(R.string.agent_chat_retry_later),
                        onRetry = {
                            pages.retry(ChatPageWay.Later)
                            onLoadLater()
                        },
                        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp).testTag(AGENT_CHAT_LATER_TAG),
                    )
                }
            }
        }
        if (showToBottom) {
            ChatToBottomButton(
                onClick = {
                    toBottomJob?.cancel()
                    toBottomJob = null
                    followSuspended = false
                    userScrolled = false
                    pinnedFocus = false
                    followForced = true
                    pinnedTargetId = null
                    if (requestedPrompt != null) cancelSeek()
                    pages.reset()
                    if (state.detached) {
                        followsBottom = true
                        onJumpToLatest()
                    } else {
                        val targetIndex = currentRows.lastIndex
                        if (targetIndex >= 0) {
                            var launched: Job? = null
                            launched = scope.launch {
                                try {
                                    ownScroll {
                                        val nearTail = (targetIndex - FAST_SCROLL_NEAR_TAIL_ITEMS).coerceAtLeast(0)
                                        if (listState.firstVisibleItemIndex < nearTail) {
                                            listState.scrollToItem(nearTail, 0)
                                        }
                                        listState.animateScrollToItem(targetIndex)
                                        if (listState.canScrollForward) {
                                            val info = listState.layoutInfo
                                            val lastInfo = info.visibleItemsInfo.lastOrNull { it.index == targetIndex }
                                            val viewportBottom = info.viewportEndOffset - info.afterContentPadding
                                            val remaining = if (lastInfo != null) {
                                                (lastInfo.offset + lastInfo.size) - viewportBottom
                                            } else {
                                                0
                                            }
                                            if (remaining > 0) {
                                                listState.animateScrollBy(
                                                    value = remaining.toFloat(),
                                                    animationSpec = tween(
                                                        durationMillis = FAST_SCROLL_TAIL_MS,
                                                        easing = FastOutSlowInEasing,
                                                    ),
                                                )
                                            }
                                        }
                                        if (listState.canScrollForward) {
                                            listState.scrollToItem(targetIndex, Int.MAX_VALUE)
                                        }
                                    }
                                    followForced = false
                                    followsBottom = true
                                } finally {
                                    if (toBottomJob === launched) {
                                        toBottomJob = null
                                    }
                                }
                            }
                            if (launched.isActive) {
                                toBottomJob = launched
                            }
                        }
                    }
                },
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 16.dp, bottom = 16.dp),
            )
        }
    }
    if (outlineOpen) {
        val entries = remember(state.items, state.promptIndex, currentPinned?.id, fromStart) {
            promptOutline(state.items, currentPinned?.id, state.promptIndex, fromStart)
        }
        PromptOutlineSheet(
            entries = entries,
            state = state,
            onPick = { id ->
                if (rows.indexOfItem(id) >= 0) {
                    if (requestedPrompt != null) cancelSeek()
                    outlineOpen = false
                    jumpToPrompt(id)
                } else {
                    seek(id)
                }
            },
            onRetryIndex = {
                // Closing and opening the list is what starts a scan again.
                onOutlineOpen(false)
                onOutlineOpen(true)
            },
            onRetrySeek = retrySeek,
            onCancelSeek = cancelSeek,
            onDismiss = { outlineOpen = false },
        )
    }
}

/** The rows of the last composition; plain memory, because changing it must not compose again. */
private class ChatRowsHolder {
    var rows: List<ChatRow> = emptyList()
}

/** One layout sample of the list: what the follow rule and the pin suspension read together. */
private data class ChatViewportSample(
    val lastVisibleIndex: Int?,
    val totalItems: Int,
    val scrolling: Boolean,
    val canScrollForward: Boolean,
)

/**
 * Floating circular button in the bottom-right corner of the chat list that smoothly and rapidly
 * returns to the bottom of the transcript and re-arms tail following (SPEC §2.5).
 *
 * @param onClick scrolls to the bottom (or jumps to latest in detached mode).
 * @param modifier the modifier for the outer 48 dp touch target.
 */
@Composable
private fun ChatToBottomButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val tokens = LocalWhistlTokens.current
    val description = stringResource(R.string.agent_chat_to_bottom)
    Box(
        modifier = modifier
            .size(MinTouchTarget)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description }
            .testTag(AGENT_CHAT_TO_BOTTOM_TAG),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            modifier = Modifier.size(CHAT_TO_BOTTOM_SIZE),
            shape = CircleShape,
            color = tokens.field,
            shadowElevation = 4.dp,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Default.KeyboardArrowDown,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

/**
 * The fixed strip that pins the active user prompt above the chat list (SPEC §2.5). The prompt is cropped to two lines so a
 * long request never takes more than a compact bar; tapping it is the accessible way back to that turn.
 *
 * @param text the prompt, with harness wrappers already removed.
 * @param onClick scrolls the list to the prompt and stops following the tail.
 * @param modifier the modifier for the strip.
 */
@Composable
private fun PinnedUserMessage(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val tokens = LocalWhistlTokens.current
    val description = stringResource(R.string.agent_chat_pinned_description)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = MinTouchTarget)
            .clip(RoundedCornerShape(CHAT_CARD_RADIUS))
            .background(tokens.field)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(CHAT_CARD_RADIUS))
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description }
            .testTag(AGENT_CHAT_PINNED_TAG)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = Icons.Default.KeyboardArrowUp,
            contentDescription = null,
            tint = tokens.muted,
            modifier = Modifier.size(16.dp),
        )
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

/** The banner that explains why the conversation is not current. It is fixed above the list; the messages stay below it. */
@Composable
private fun ChatStatusBanner(state: ChatUiState, onRetry: () -> Unit, modifier: Modifier = Modifier) {
    val tokens = LocalWhistlTokens.current
    val text = chatAvailabilityText(state.availability, state.unsupportedReason, state.unsupportedHarness)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(CHAT_CARD_RADIUS))
            .background(tokens.field)
            .padding(12.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                color = when (state.availability) {
                    ChatAvailability.ReadError, ChatAvailability.NoBase64 -> MaterialTheme.colorScheme.error
                    ChatAvailability.Offline, ChatAvailability.Connecting -> tokens.muted
                    else -> tokens.dim
                },
            )
            if (state.availability == ChatAvailability.ReadError) {
                TextButton(onClick = onRetry, modifier = Modifier.heightIn(min = MinTouchTarget)) {
                    Text(stringResource(R.string.agent_chat_retry))
                }
            }
        }
    }
}

/** The transient notice for a new harness session: the conversation on screen belongs to the previous one (V6). */
@Composable
private fun SessionNotice(modifier: Modifier = Modifier) {
    val tokens = LocalWhistlTokens.current
    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(CHAT_CARD_RADIUS))
            .background(tokens.field)
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Text(
            text = stringResource(R.string.agent_chat_session_new),
            style = MaterialTheme.typography.bodySmall,
            color = tokens.dim,
            modifier = Modifier.testTag(AGENT_CHAT_NOTICE_TAG),
        )
    }
}

/**
 * One normalized conversation item, in plain text and with a light markdown subset for the assistant (V13).
 *
 * @param revealed the part of an assistant reply the paced reveal shows now, or `null` to show it whole.
 * @param expansion which tool outputs and thoughts are open; the list shares one, so they survive scrolling away.
 */
@Composable
internal fun ChatItemRow(item: ChatItem, revealed: String? = null, expansion: ChatExpansion = remember { ChatExpansion() }) {
    when (item) {
        is ChatItem.User -> ChatBubble(
            label = stringResource(R.string.agent_chat_user),
            text = item.text,
            accent = true,
            images = item.images,
        )

        is ChatItem.Assistant -> if (item.changes.isEmpty()) {
            ChatBubble(
                label = stringResource(R.string.agent_chat_assistant),
                text = revealed ?: item.text,
                accent = false,
                markdown = true,
            )
        } else {
            // The turn's change summary sits under the reply that closes it, as in the agent-chat mod.
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                ChatBubble(
                    label = stringResource(R.string.agent_chat_assistant),
                    text = revealed ?: item.text,
                    accent = false,
                    markdown = true,
                )
                TurnChanges(item.changes)
            }
        }

        is ChatItem.Thought -> ThoughtRow(item, expanded = item.id in expansion.open, onToggle = { expansion.toggle(item.id) })
        is ChatItem.Tool -> ToolRow(item, expanded = item.id in expansion.open, onToggle = { expansion.toggle(item.id) })
        is ChatItem.Question -> QuestionRow(
            item = item,
            interactive = false,
            answering = false,
            onSelectOption = {},
            onCancel = {},
        )
        is ChatItem.Notice -> NoticeRow(item)
    }
}

/**
 * A question in its transcript position; interactive only when it is the last running question with no user reply
 * after it and the terminal is live and connected. After one tap, options disable and the card shows Answering.
 */
@Composable
private fun QuestionRow(
    item: ChatItem.Question,
    interactive: Boolean,
    answering: Boolean,
    onSelectOption: (Int) -> Unit,
    onCancel: () -> Unit,
) {
    val tokens = LocalWhistlTokens.current
    val cancelled = item.status == ChatQuestionStatus.Cancelled
    val runningAnswering = item.status == ChatQuestionStatus.Running && answering
    val status = when {
        runningAnswering -> stringResource(R.string.agent_chat_question_answering)
        item.status == ChatQuestionStatus.Running -> stringResource(R.string.agent_chat_question_waiting)
        item.status == ChatQuestionStatus.Answered -> stringResource(R.string.agent_chat_question_answered)
        else -> stringResource(R.string.agent_chat_question_cancelled)
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (cancelled) 0.55f else 1f)
            .clip(RoundedCornerShape(CHAT_CARD_RADIUS))
            .background(tokens.field)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = status,
            style = MaterialTheme.typography.labelMedium,
            color = if (cancelled) tokens.muted else MaterialTheme.colorScheme.primary,
        )
        Text(
            text = item.prompt,
            style = MaterialTheme.typography.bodyLarge,
            color = tokens.dim,
        )
        item.options.forEachIndexed { index, option ->
            val selected = item.status == ChatQuestionStatus.Answered && option.label in item.selectedLabels
            val optionBackground = when {
                selected || interactive || runningAnswering -> MaterialTheme.colorScheme.surface
                else -> Color.Transparent
            }
            val optionDescription = stringResource(R.string.agent_chat_question_option_answer, option.label)
            val optionModifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(optionBackground)
                .let { base ->
                    when {
                        interactive -> base
                            .heightIn(min = MinTouchTarget)
                            .semantics { contentDescription = optionDescription }
                            .clickable(role = Role.Button, onClick = { onSelectOption(index) })
                        runningAnswering -> base
                            .heightIn(min = MinTouchTarget)
                            .alpha(0.6f)
                            .semantics { contentDescription = optionDescription }
                            .clickable(enabled = false, role = Role.Button, onClick = {})
                        else -> base
                    }
                }
                .padding(horizontal = 10.dp, vertical = 8.dp)
            Column(
                modifier = optionModifier,
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = option.label,
                        style = MaterialTheme.typography.bodyMedium,
                        color = tokens.dim,
                        modifier = Modifier.weight(1f),
                    )
                    if (selected) {
                        Text(
                            text = stringResource(R.string.agent_chat_question_selected),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                option.description?.let { description ->
                    Text(
                        text = description,
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.muted,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        if (item.status == ChatQuestionStatus.Running && (interactive || runningAnswering)) {
            TextButton(
                onClick = onCancel,
                enabled = interactive,
                modifier = Modifier.heightIn(min = MinTouchTarget),
            ) {
                Text(stringResource(R.string.agent_chat_question_cancel))
            }
        }
    }
}

/**
 * A user or assistant turn: the user turn sits right-aligned in a light tonal surface without a heavy bubble, while
 * the assistant turn renders full-width on the screen background so its prose is the visual protagonist.
 */
@Composable
private fun ChatBubble(
    label: String,
    text: String,
    accent: Boolean,
    images: Int = 0,
    markdown: Boolean = false,
) {
    val tokens = LocalWhistlTokens.current
    if (accent) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 36.dp),
            contentAlignment = Alignment.CenterEnd,
        ) {
            Column(
                modifier = Modifier
                    .clip(RoundedCornerShape(14.dp))
                    .background(tokens.field)
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(14.dp))
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    color = tokens.muted,
                )
                SelectionContainer {
                    Text(
                        text = text,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                if (images > 0) {
                    Text(
                        text = pluralStringResource(R.plurals.agent_chat_images, images, images),
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.muted,
                    )
                }
            }
        }
    } else {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 2.dp, vertical = 2.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = tokens.dim,
            )
            SelectionContainer {
                if (markdown) {
                    AssistantMarkdown(text)
                } else {
                    Text(
                        text = text,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
    }
}

/** Thinking is in the public transcript, collapsed and visually secondary by default; expanding shows selectable text. */
@Composable
private fun ThoughtRow(item: ChatItem.Thought, expanded: Boolean, onToggle: () -> Unit) {
    val tokens = LocalWhistlTokens.current
    val outline = MaterialTheme.colorScheme.outlineVariant
    val label = stringResource(R.string.agent_chat_thought)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 2.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .clickable(role = Role.Button, onClick = onToggle)
                .heightIn(min = MinTouchTarget)
                .padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = tokens.muted,
                modifier = Modifier.weight(1f),
            )
            Icon(
                imageVector = if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                contentDescription = stringResource(
                    if (expanded) R.string.agent_chat_hide_thought else R.string.agent_chat_show_thought,
                ),
                tint = tokens.muted,
                modifier = Modifier.size(18.dp),
            )
        }
        if (expanded) {
            SelectionContainer {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 8.dp, end = 6.dp, bottom = 6.dp)
                        .drawBehind {
                            val x = if (layoutDirection == LayoutDirection.Rtl) size.width else 0f
                            drawLine(
                                color = outline,
                                start = Offset(x, 0f),
                                end = Offset(x, size.height),
                                strokeWidth = 2.dp.toPx(),
                            )
                        }
                        .padding(start = 10.dp),
                ) {
                    AssistantMarkdown(
                        text = item.text,
                        baseStyle = MaterialTheme.typography.bodySmall,
                        baseColor = tokens.muted,
                    )
                }
            }
        }
    }
}

/** One compact tool call and, when it has arrived, its horizontally scrollable result associated by call id. */
@Composable
private fun ToolRow(item: ChatItem.Tool, expanded: Boolean, onToggle: () -> Unit) {
    val tokens = LocalWhistlTokens.current
    val shape = RoundedCornerShape(CHAT_CODE_RADIUS)
    // The action in its tense says whether the call still runs ("Running 1 command"); only a failure needs a word more.
    val action = toolActionLabel(item)
    val label = pluralStringResource(action.res, action.count, action.count)
    val labelColour = if (item.status == ChatToolStatus.Running) tokens.working else MaterialTheme.colorScheme.onSurface
    // A known action already says what the call is; an unknown tool keeps its own name beside its subject.
    // A call whose subject is its own name (an MCP tool with no string argument) says it once.
    val subject = if (item.action == ChatToolAction.Other && item.title != null && item.title != item.name) {
        "${item.name} · ${item.title}" // i18n-ok: harness names joined by a separator, no words of the app
    } else {
        item.title ?: item.name
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(tokens.field)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(enabled = item.output.isNotEmpty(), role = Role.Button, onClick = onToggle)
                .heightIn(min = MinTouchTarget)
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    color = labelColour,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subject,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = WhistlMono,
                    color = tokens.muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (item.status == ChatToolStatus.Failed) {
                Text(
                    text = stringResource(R.string.agent_chat_tool_failed),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            if (item.output.isNotEmpty()) {
                Icon(
                    imageVector = if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                    contentDescription = stringResource(
                        if (expanded) R.string.agent_chat_hide_output else R.string.agent_chat_show_output,
                    ),
                    tint = tokens.muted,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
        if (expanded && item.output.isNotEmpty()) {
            HorizontalDivider(thickness = 1.dp, color = MaterialTheme.colorScheme.outlineVariant)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 10.dp, vertical = 8.dp),
            ) {
                SelectionContainer {
                    Text(
                        text = item.output,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = WhistlMono,
                        color = tokens.dim,
                        softWrap = false,
                    )
                }
            }
        }
    }
}

/** Chips the change summary shows before folding the rest into "+N more". */
private const val CHANGE_CHIPS_MAX: Int = 5

/**
 * What a turn changed, under its last reply: "Edited 3 files +42 −7" and a chip per file (its basename and its own
 * counts), the first [CHANGE_CHIPS_MAX] of them. A count of zero is not drawn, so a file named without its text shows
 * no numbers rather than "+0 −0".
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TurnChanges(changes: List<ChatFileChange>) {
    val tokens = LocalWhistlTokens.current
    val totals = changeTotals(changes)
    FlowRow(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 2.dp)
            .testTag(AGENT_CHAT_CHANGES_TAG),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            modifier = Modifier.align(Alignment.CenterVertically),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = Icons.Default.Edit,
                contentDescription = null,
                tint = tokens.dim,
                modifier = Modifier.size(14.dp),
            )
            Text(
                text = pluralStringResource(R.plurals.agent_chat_edited_files, totals.files, totals.files),
                style = MaterialTheme.typography.labelMedium,
                color = tokens.dim,
            )
            ChangeCounts(totals.added, totals.removed)
        }
        changes.take(CHANGE_CHIPS_MAX).forEach { change ->
            FileChangeChip(change, Modifier.align(Alignment.CenterVertically))
        }
        val more = changes.size - CHANGE_CHIPS_MAX
        if (more > 0) {
            Text(
                text = pluralStringResource(R.plurals.agent_chat_more_files, more, more),
                style = MaterialTheme.typography.labelSmall,
                color = tokens.dim,
                modifier = Modifier.align(Alignment.CenterVertically),
            )
        }
    }
}

/** One changed file: its basename, and its own counts when the edit carried its text. */
@Composable
private fun FileChangeChip(change: ChatFileChange, modifier: Modifier = Modifier) {
    val tokens = LocalWhistlTokens.current
    val name = change.file.substringAfterLast('/').substringAfterLast('\\')
    val counted = change.added > 0 || change.removed > 0
    val description = stringResource(R.string.agent_chat_changes_description, name, change.added, change.removed)
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(4.dp))
            .background(tokens.field)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(4.dp))
            .then(if (counted) Modifier.semantics(mergeDescendants = true) { contentDescription = description } else Modifier)
            .padding(horizontal = 6.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Text(
            text = name,
            style = MaterialTheme.typography.labelSmall,
            fontFamily = WhistlMono,
            color = tokens.dim,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 180.dp),
        )
        ChangeCounts(change.added, change.removed)
    }
}

/** "+A −R" in the theme's success and error colours; a zero side is left out. */
@Composable
private fun ChangeCounts(added: Int, removed: Int) {
    if (added <= 0 && removed <= 0) return
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        if (added > 0) {
            Text(
                text = stringResource(R.string.agent_chat_change_added, added),
                style = MaterialTheme.typography.labelSmall,
                fontFamily = WhistlMono,
                color = LocalWhistlTokens.current.done,
            )
        }
        if (removed > 0) {
            Text(
                text = stringResource(R.string.agent_chat_change_removed, removed),
                style = MaterialTheme.typography.labelSmall,
                fontFamily = WhistlMono,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

/** A transcript notice: interruption, compaction, a slash command or a harness error. */
@Composable
private fun NoticeRow(item: ChatItem.Notice) {
    val tokens = LocalWhistlTokens.current
    val text = when (item.kind) {
        ChatNoticeKind.Compacted -> stringResource(R.string.agent_chat_compacted)
        ChatNoticeKind.Interrupted -> stringResource(R.string.agent_chat_interrupted)
        ChatNoticeKind.TurnFailed -> stringResource(R.string.agent_chat_turn_failed)
        ChatNoticeKind.Command -> stringResource(R.string.agent_chat_command, item.detail.orEmpty())
        ChatNoticeKind.CommandError -> stringResource(R.string.agent_chat_command_error, item.detail.orEmpty())
        ChatNoticeKind.Harness -> item.detail.orEmpty()
    }
    val colour = when (item.level) {
        ChatNoticeLevel.Info -> tokens.muted
        ChatNoticeLevel.Warning -> tokens.blocked
        ChatNoticeLevel.Error -> MaterialTheme.colorScheme.error
    }
    SelectionContainer {
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = colour,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
    }
}

/** The words for a chat availability state. */
@Composable
private fun chatAvailabilityText(
    availability: ChatAvailability,
    unsupportedReason: ChatUnsupportedReason?,
    unsupportedHarness: String?,
): String = when (availability) {
    ChatAvailability.Loading -> stringResource(R.string.agent_chat_loading)
    ChatAvailability.Ready -> stringResource(R.string.agent_chat_ready)
    ChatAvailability.Unsupported -> when (unsupportedReason) {
        ChatUnsupportedReason.MissingPython -> stringResource(R.string.agent_chat_unsupported_python)
        ChatUnsupportedReason.NoAdapter, null -> if (unsupportedHarness != null) {
            stringResource(R.string.agent_chat_unsupported_harness, unsupportedHarness)
        } else {
            stringResource(R.string.agent_chat_unsupported)
        }
    }

    ChatAvailability.WaitingMetadata -> stringResource(R.string.agent_chat_waiting_metadata)
    ChatAvailability.WaitingTranscript -> stringResource(R.string.agent_chat_waiting_transcript)
    ChatAvailability.WaitingDatabase -> stringResource(R.string.agent_chat_waiting_database)
    ChatAvailability.Offline -> stringResource(R.string.agent_chat_offline)
    ChatAvailability.Connecting -> stringResource(R.string.agent_chat_connecting)
    ChatAvailability.ReadError -> stringResource(R.string.agent_chat_read_error)
    ChatAvailability.NoBase64 -> stringResource(R.string.agent_chat_no_base64)
    ChatAvailability.Finished -> stringResource(R.string.agent_chat_finished)
}

/** The shortcut keys in the order Settings holds them. Ctrl shows armed; a disabled bar does nothing when tapped. */
@Composable
private fun KeyBar(
    state: AgentUiState,
    onKey: (ShortcutKey) -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalWhistlTokens.current
    Row(
        modifier = modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        var index = 0
        while (index < state.keyBar.size) {
            val key = state.keyBar[index]
            if (ShortcutBar.isArrow(key)) {
                // The bundle is one cluster: the four arrows share a container instead of four separate buttons.
                ArrowCluster(enabled = state.canType, onKey = onKey)
                while (index < state.keyBar.size && ShortcutBar.isArrow(state.keyBar[index])) index++
                continue
            }
            val armed = key == ShortcutKey.CTRL && state.ctrlArmed
            val description = if (armed) {
                stringResource(R.string.agent_ctrl_armed_description)
            } else {
                stringResource(keyNameRes(key))
            }
            Button(
                onClick = { onKey(key) },
                enabled = state.canType,
                // Held, a key repeats: erasing a printed line, or walking back through one, is a hold and not twenty taps
                // (0.6.3). A tap is still a single press, and a drag along the bar sends nothing.
                modifier = Modifier
                    .holdToRepeat(enabled = state.canType) { onKey(key) }
                    .heightIn(min = MinTouchTarget)
                    .widthIn(min = MinTouchTarget)
                    .semantics { contentDescription = description },
                contentPadding = PaddingValues(horizontal = 10.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (armed) MaterialTheme.colorScheme.primary else tokens.field,
                    contentColor = if (armed) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                    disabledContainerColor = tokens.field,
                    disabledContentColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
                ),
            ) {
                Text(text = key.label, fontFamily = WhistlMono, style = MaterialTheme.typography.labelLarge)
            }
            index++
        }
    }
}

/**
 * The arrow bundle in one compact cluster: four cells sharing a container, no gaps and no per-key chrome, so the bar keeps
 * room for the other keys. Each cell is still a 48 dp touch target and still names its key; the bundle is enabled or
 * disabled as a whole (Settings holds it as one entry).
 *
 * @param enabled whether the terminal takes input.
 * @param onKey called with the arrow that was tapped.
 */
@Composable
private fun ArrowCluster(enabled: Boolean, onKey: (ShortcutKey) -> Unit) {
    val tokens = LocalWhistlTokens.current
    val ink = if (enabled) {
        MaterialTheme.colorScheme.onSurface
    } else {
        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
    }
    // One control, always there: the four arrows are segments of a single rounded container, separated by hairlines
    // instead of gaps. It never collapses — sending an arrow must stay one tap, and stepping up three lines must not
    // mean opening the bundle three times (0.3.4). Each segment is a 48 dp target, which is what keeps it this wide;
    // narrower would either break the touch target or need a popover, and a popover is what made it impractical.
    Row(
        modifier = Modifier
            .heightIn(min = MinTouchTarget)
            .background(tokens.field, RoundedCornerShape(8.dp)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ShortcutBar.ARROWS.forEachIndexed { index, arrow ->
            val description = stringResource(keyNameRes(arrow))
            if (index > 0) {
                Box(
                    modifier = Modifier
                        .width(0.5.dp)
                        .height(18.dp)
                        .background(tokens.muted.copy(alpha = if (enabled) 0.30f else 0.14f)),
                )
            }
            Box(
                modifier = Modifier
                    .size(width = ARROW_CELL_WIDTH, height = MinTouchTarget)
                    // A tap sends exactly one key, on release, so a finger that slides along the bar never fires one
                    // (0.5.8). Held past [ARROW_HOLD_MS] the key repeats every [ARROW_REPEAT_MS], which is what walking
                    // back through a long line needs.
                    .pointerInput(arrow, enabled) {
                        if (!enabled) return@pointerInput
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            var dragged = false
                            var releasedEarly = false
                            val held = withTimeoutOrNull(ARROW_HOLD_MS) {
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val change = event.changes.firstOrNull { it.id == down.id }
                                        ?: return@withTimeoutOrNull true
                                    if (change.positionChange().getDistance() > viewConfiguration.touchSlop) {
                                        dragged = true
                                        return@withTimeoutOrNull true
                                    }
                                    if (!change.pressed) {
                                        releasedEarly = true
                                        return@withTimeoutOrNull true
                                    }
                                }
                                @Suppress("UNREACHABLE_CODE")
                                true
                            }
                            when {
                                held == null -> {
                                    // Still down: the hold has begun.
                                    onKey(arrow)
                                    var finished = false
                                    while (!finished) {
                                        val tick = withTimeoutOrNull(ARROW_REPEAT_MS) {
                                            while (true) {
                                                val event = awaitPointerEvent()
                                                val change = event.changes.firstOrNull { it.id == down.id }
                                                    ?: return@withTimeoutOrNull true
                                                if (!change.pressed) return@withTimeoutOrNull true
                                                if (change.positionChange().getDistance() > viewConfiguration.touchSlop) {
                                                    return@withTimeoutOrNull true
                                                }
                                            }
                                            @Suppress("UNREACHABLE_CODE")
                                            true
                                        }
                                        finished = tick != null
                                        if (!finished) onKey(arrow)
                                    }
                                }
                                releasedEarly && !dragged -> onKey(arrow)
                                else -> Unit
                            }
                        }
                    }
                    .semantics {
                        contentDescription = description
                        if (!enabled) disabled()
                    },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = arrow.label,
                    fontFamily = WhistlMono,
                    style = MaterialTheme.typography.labelMedium,
                    color = ink,
                )
            }
        }
    }
}

/**
 * The key as the hint shows it: its name, with "Ctrl+" in front when it was sent with Ctrl.
 *
 * @param key the last key sent.
 * @return the text the hint line shows for the key.
 */
@Composable
private fun sentKeyText(key: SentKey): String =
    if (key.ctrl) stringResource(R.string.agent_key_ctrl, key.label) else key.label

/**
 * The one line a thumb types in (0.6.0): a compact field with the machine's user as its placeholder, and Send beside it.
 * Tap sends the line with Return; holding it presses the same text as keys, without Return (0.6.1), which is what a TUI
 * that waits on one key needs. It contains only the field and Send because a model control must not cost typing space.
 *
 * @param state the screen's state, for whether input is on and what is typed.
 * @param onInput called with the field's value as the user edits it.
 * @param onSend called to send the line, with Return.
 * @param onSendKeys called to press the text as keys, without Return.
 * @param keyboardRequest bumped when the terminal is tapped, to bring the keyboard back.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun InputRow(
    state: AgentUiState,
    onInput: (TextFieldValue) -> Unit,
    onSend: () -> Unit,
    onSendKeys: () -> Unit,
    keyboardRequest: Int,
    modifier: Modifier = Modifier,
    sendGap: Dp = INPUT_SEND_GAP,
) {
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = remember { FocusRequester() }
    val scope = rememberCoroutineScope()
    val tokens = LocalWhistlTokens.current
    val fieldColor = tokens.field
    val sendLabel = stringResource(R.string.agent_send)

    fun openKeyboard() {
        scope.launch {
            runCatching { focus.requestFocus() }
            // The IME is asked for after the focus has been applied: asking in the same frame is a race the device loses.
            withFrameNanos { }
            keyboard?.show()
        }
    }
    LaunchedEffect(state.canType) { if (state.canType) openKeyboard() }
    LaunchedEffect(keyboardRequest) { if (keyboardRequest > 0) openKeyboard() }

    Row(verticalAlignment = Alignment.CenterVertically, modifier = modifier.fillMaxWidth()) {
        Box(
            modifier = Modifier.weight(1f).heightIn(min = INPUT_HEIGHT).testTag(AGENT_INPUT_TAG),
        ) {
            BasicTextField(
                value = state.input,
                onValueChange = onInput,
                enabled = state.canType,
                // The keyboard's Return breaks the line, as it would in any editor: the line is sent by the button alone, so a
                // long prompt can be written before it goes (0.6.3).
                singleLine = false,
                maxLines = INPUT_MAX_LINES,
                textStyle = MaterialTheme.typography.bodyMedium.copy(
                    fontFamily = WhistlMono,
                    color = if (state.canType) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                    },
                ),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                // A terminal takes the keys it is given: no auto-capitalisation, no smart punctuation (0.5.9).
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.None,
                    autoCorrectEnabled = false,
                    imeAction = ImeAction.Default,
                    keyboardType = KeyboardType.Ascii,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = INPUT_HEIGHT)
                    .focusRequester(focus)
                    .drawBehind {
                        drawRoundRect(
                            color = fieldColor,
                            cornerRadius = CornerRadius(INPUT_RADIUS.toPx()),
                        )
                    }
                    .padding(horizontal = 12.dp),
                decorationBox = { inner ->
                    Box(contentAlignment = Alignment.CenterStart) {
                        if (state.input.text.isEmpty()) {
                            // Idle and empty: the field says whose line it is.
                            Text(
                                text = state.user,
                                fontFamily = WhistlMono,
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (state.canType) tokens.muted else tokens.muted.copy(alpha = 0.38f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        inner()
                    }
                },
            )
        }
        Spacer(Modifier.width(sendGap))
        // Tap sends the line with Return; holding it sends the same text as keys, without Return — the way a TUI asks
        // for one key after a leader such as Ctrl+X (0.6.1).
        Box(
            modifier = Modifier
                .size(INPUT_HEIGHT)
                .clip(CircleShape)
                .combinedClickable(
                    enabled = state.canSend,
                    onClick = onSend,
                    onLongClick = onSendKeys,
                )
                .testTag(AGENT_SEND_TAG)
                .semantics { contentDescription = sendLabel },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_send),
                contentDescription = null,
                tint = when {
                    state.canSend -> MaterialTheme.colorScheme.primary
                    state.canType -> tokens.muted
                    else -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                },
            )
        }
    }
}

/** The test tag of the input field. */
const val AGENT_INPUT_TAG: String = "agent-input"

/** Test tag for the composer subtree, which must contain no model control. */
const val AGENT_COMPOSER_TAG: String = "agent-composer"

/** The test tag of the send button. */
const val AGENT_SEND_TAG: String = "agent-send"

/** The height of the input row: one compact line, and no smaller than a touch target. */
private val INPUT_HEIGHT: Dp = MinTouchTarget
private val INPUT_SEND_GAP: Dp = 4.dp
private val COMPOSER_GUTTER: Dp = 8.dp

/** The corner radius of the input field. */
private val INPUT_RADIUS: Dp = 10.dp

/** How many lines the field grows to before it scrolls: a prompt, not a paragraph. */
private const val INPUT_MAX_LINES: Int = 4

/** The test tag of the keyboard toggle. */
const val AGENT_KEYBOARD_TOGGLE_TAG: String = "agent-keyboard-toggle"


/** How many characters the keyboard's mirror keeps; the terminal owns the line, this only recognises deletions. */
private const val SHADOW_LIMIT: Int = 256



/** The test tag of the invisible field that receives the keyboard. */
const val AGENT_KEYBOARD_TAG: String = "agent-keyboard"

/** The terminal's font size in sp (SPEC §2.6): small 11, medium 12.5, large 14.5, as the prototype sets them. */
fun fontSizeFor(size: FontSize): TextUnit = when (size) {
    FontSize.Small -> 11.sp
    FontSize.Medium -> 12.5.sp
    FontSize.Large -> 14.5.sp
}

/** The label resource for a status-bar label. */
private fun statusLabelRes(label: AgentStatusLabel): Int = when (label) {
    AgentStatusLabel.Working -> R.string.status_working
    AgentStatusLabel.NeedsYou -> R.string.status_needs_you
    AgentStatusLabel.Done -> R.string.status_done
    AgentStatusLabel.Idle -> R.string.status_idle
    AgentStatusLabel.Error -> R.string.status_error
    AgentStatusLabel.Plain -> R.string.status_plain
    AgentStatusLabel.Finished -> R.string.status_finished
    AgentStatusLabel.Offline -> R.string.machine_status_offline
}

