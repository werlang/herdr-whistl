package io.github.werlang.whistl.ui.space

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.werlang.whistl.R
import io.github.werlang.whistl.data.StartChoice
import io.github.werlang.whistl.ui.agentLabelRes
import io.github.werlang.whistl.ui.agent.TerminalModeIcon
import io.github.werlang.whistl.ui.agents.AgentMenuSheet
import io.github.werlang.whistl.ui.agents.NoticeBar
import io.github.werlang.whistl.ui.components.MiddleEllipsisPath
import io.github.werlang.whistl.ui.components.MinTouchTarget
import io.github.werlang.whistl.ui.components.SheetDragHandle
import io.github.werlang.whistl.ui.components.StatusLabel
import io.github.werlang.whistl.ui.components.machineStatusColor
import io.github.werlang.whistl.ui.components.machineStatusLabelRes
import io.github.werlang.whistl.ui.components.whistlButtonColors
import io.github.werlang.whistl.ui.machines.MachineStatus
import io.github.werlang.whistl.ui.machines.SHEET_ROW_ICON_SIZE
import io.github.werlang.whistl.ui.spaces.CloseSpaceSheet
import io.github.werlang.whistl.ui.spaces.FolderState
import io.github.werlang.whistl.ui.spaces.RenameSpaceSheet
import io.github.werlang.whistl.ui.spaces.SpaceMenuSheet
import io.github.werlang.whistl.ui.spaces.unresolvedTextRes
import io.github.werlang.whistl.ui.statusColor
import io.github.werlang.whistl.ui.theme.LocalWhistlTokens
import io.github.werlang.whistl.ui.theme.WhistlMono

/** The test tag of the Space detail screen. */
const val SPACE_DETAIL_TAG: String = "space-detail"

/** The test tag of the Space detail's Back button. */
const val SPACE_DETAIL_BACK_TAG: String = "space-detail-back"

/** The test tag of the Space detail's own overflow menu button. */
const val SPACE_DETAIL_MENU_TAG: String = "space-detail-menu"

/** The test tag of the New agent button. */
const val NEW_AGENT_TAG: String = "new-agent"

/** The test tag of the picker sheet. */
const val PICKER_SHEET_TAG: String = "picker-sheet"

/** The test tag of the picker's Terminal row. */
const val PICKER_TERMINAL_TAG: String = "picker-terminal"

/**
 * The test tag of one agent row of the Space detail: `detail-agent-<address>`.
 *
 * @param address the terminal's address.
 * @return the tag.
 */
fun detailAgentTag(address: String): String = "detail-agent-$address" // i18n-ok: test tag, never shown

/**
 * The test tag of one installed agent in the picker: `picker-agent-<id>`.
 *
 * @param id the agent's id.
 * @return the tag.
 */
fun pickerAgentTag(id: String): String = "picker-agent-$id" // i18n-ok: test tag, never shown

/**
 * The Space detail destination: the space's header and its own overflow menu, its agents, the New agent button, and the picker
 * it opens. An agent that starts opens at once; a tapped agent row opens its Agent screen.
 *
 * @param model the Space detail view model, for this space.
 * @param onOpenAgent called with an agent's address to open its Agent screen.
 * @param onBack called to leave the screen.
 * @param modifier the modifier for the screen.
 */
@Composable
fun SpaceDetailRoute(
    model: SpaceDetailViewModel,
    onOpenAgent: (String) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by model.state.collectAsState()
    LaunchedEffect(state.opened) {
        state.opened?.let { address ->
            model.consumeOpened()
            onOpenAgent(address)
        }
    }
    // The space was closed here: its screen leaves for the previous one.
    LaunchedEffect(state.closed) {
        if (state.closed) onBack()
    }
    SpaceDetailScreen(
        state = state,
        onOpenAgent = onOpenAgent,
        onNewAgent = model::openPicker,
        onBack = onBack,
        onSpaceMenu = model::openSpaceMenu,
        onMenu = model::openMenu,
        onDismissNotice = model::dismissNotice,
        modifier = modifier,
    )
    // The same sheet as the Agents list, so the actions are the same wherever an agent is shown (SPEC §2.4).
    state.menu?.let { menu ->
        AgentMenuSheet(
            menu = menu,
            onInterrupt = model::interrupt,
            onAskClose = model::askClose,
            onCancelClose = model::cancelClose,
            onClose = model::close,
            onStartRename = model::startRename,
            onDraft = model::renameDraft,
            onConfirmRename = model::confirmRename,
            onTogglePin = model::togglePin,
            onShowLimits = model::showLimits,
            onDismiss = model::closeMenu,
        )
    }
    state.picker?.let { picker ->
        PickerSheet(
            picker = picker,
            machineName = state.machineName,
            onChoose = model::start,
            onDismiss = model::closePicker,
        )
    }
    // The space's own menu, on the screen it lives on: the row that would open this screen is left out, because it is
    // already here.
    state.spaceMenu?.let { ref ->
        SpaceMenuSheet(
            ref = ref,
            onPin = model::toggleSpacePin,
            onMoveUp = model::moveSpaceUp,
            onMoveDown = model::moveSpaceDown,
            onRename = model::askRenameSpace,
            onClose = model::askCloseSpace,
            onNewAgent = null,
            onDismiss = model::closeSpaceMenu,
        )
    }
    state.spaceRename?.let { ui ->
        RenameSpaceSheet(
            ui = ui,
            onDraft = model::editRenameSpace,
            onSave = model::confirmRenameSpace,
            onCancel = model::cancelRenameSpace,
        )
    }
    state.spaceClose?.let { ui ->
        CloseSpaceSheet(ui = ui, onConfirm = model::confirmCloseSpace, onCancel = model::cancelCloseSpace)
    }
}

/**
 * The Space detail's screen, without its picker.
 *
 * @param state what the screen shows.
 * @param onOpenAgent called with an agent's address.
 * @param onNewAgent called when New agent is tapped; it does nothing while New agent is off.
 * @param onBack called to leave.
 * @param onSpaceMenu called when the space's overflow button is tapped.
 * @param modifier the modifier for the screen.
 */
@Composable
fun SpaceDetailScreen(
    state: SpaceDetailUiState,
    onOpenAgent: (String) -> Unit,
    onNewAgent: () -> Unit,
    onBack: () -> Unit,
    onSpaceMenu: () -> Unit = {},
    onMenu: (DetailAgent) -> Unit = {},
    onDismissNotice: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier.fillMaxSize().testTag(SPACE_DETAIL_TAG)) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(modifier = Modifier.fillMaxWidth().padding(start = 8.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onBack, modifier = Modifier.heightIn(min = MinTouchTarget).testTag(SPACE_DETAIL_BACK_TAG)) {
                    Text(stringResource(R.string.common_back))
                }
                // The space's own menu: Pin/Unpin, Move up, Move down, Rename and Close space. A space that is gone has
                // nothing to act on, so the button is left out (SPEC §2.3).
                if (!state.missing) {
                    Spacer(Modifier.weight(1f))
                    IconButton(onClick = onSpaceMenu, modifier = Modifier.size(MinTouchTarget).testTag(SPACE_DETAIL_MENU_TAG)) {
                        Icon(
                            imageVector = Icons.Filled.MoreVert,
                            contentDescription = stringResource(R.string.space_options),
                        )
                    }
                }
            }
            if (state.missing) {
                MissingSpace(
                    onBack = onBack,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
                return@Box
            }
            Header(state)
            state.notice?.let { notice -> NoticeBar(notice = notice, onDismiss = onDismissNotice) }
            if (state.agents.isEmpty()) {
                EmptyAgents(Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            }
            LazyColumn(
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 96.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(state.agents, key = { it.address }) { agent ->
                    AgentRowView(agent = agent, onOpen = { onOpenAgent(agent.address) }, onMenu = { onMenu(agent) })
                }
            }
        }
        NewAgentButton(
            ui = state.newAgent,
            machineName = state.machineName,
            onClick = onNewAgent,
            modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
        )
    }
}

/**
 * The state of a space that is gone: a bordered box with the title, the explanation and the way back (SPEC §2.3).
 *
 * @param onBack called when Back to Spaces is tapped.
 * @param modifier the modifier for the box.
 */
@Composable
private fun MissingSpace(onBack: () -> Unit, modifier: Modifier) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .border(BorderStroke(1.dp, LocalWhistlTokens.current.field), RoundedCornerShape(14.dp))
            .padding(horizontal = 18.dp, vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = stringResource(R.string.space_detail_missing_title),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { heading() },
        )
        Text(
            text = stringResource(R.string.space_detail_missing),
            style = MaterialTheme.typography.bodyMedium,
            color = LocalWhistlTokens.current.muted,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(6.dp))
        Button(
            onClick = onBack,
            colors = whistlButtonColors(),
            modifier = Modifier.heightIn(min = MinTouchTarget),
        ) {
            Text(stringResource(R.string.space_detail_missing_back))
        }
    }
}

/**
 * The header: the space's name, `machine:folder` in monospace, the folder's state, and the machine's state when it is not
 * connected.
 *
 * @param state the screen's state.
 */
@Composable
private fun Header(state: SpaceDetailUiState) {
    val tokens = LocalWhistlTokens.current
    Column(
        modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = state.name,
            style = MaterialTheme.typography.headlineMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.semantics { heading() },
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                // The colon is the separator before the path; with no path it would be a dangling "rpi5:".
                text = if (state.folder.isBlank()) {
                    state.machineName
                } else {
                    stringResource(R.string.space_detail_header, state.machineName)
                },
                style = MaterialTheme.typography.bodyMedium,
                fontFamily = WhistlMono,
                color = tokens.muted,
                maxLines = 1,
            )
            if (state.folder.isNotBlank()) {
                MiddleEllipsisPath(
                    path = state.folder,
                    style = MaterialTheme.typography.bodyMedium.copy(fontFamily = WhistlMono),
                    color = tokens.muted,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        when (val folder = state.folderState) {
            FolderState.Resolved, FolderState.None -> Unit
            FolderState.NotChecked -> Text(
                text = stringResource(R.string.space_folder_not_checked),
                style = MaterialTheme.typography.bodySmall,
                color = tokens.muted,
            )

            is FolderState.Unavailable -> Text(
                text = stringResource(unresolvedTextRes(folder.reason)),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        if (state.machineOffline || state.machineStatus != MachineStatus.Connected) {
            val status = state.machineStatus
            val label = stringResource(machineStatusLabelRes(status, state.machineIssue))
            Text(
                text = if (status == MachineStatus.Offline) {
                    stringResource(R.string.space_detail_offline, state.machineName)
                } else {
                    stringResource(R.string.space_detail_machine_state, state.machineName, label)
                },
                style = MaterialTheme.typography.bodyMedium,
                color = machineStatusColor(status, state.machineIssue),
            )
        }
    }
}

/** The empty state of a space with no agents (SPEC §2.3). */
@Composable
private fun EmptyAgents(modifier: Modifier) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .border(BorderStroke(1.dp, LocalWhistlTokens.current.field), RoundedCornerShape(14.dp))
            .padding(horizontal = 18.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = stringResource(R.string.space_detail_empty_title),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
        )
        Text(
            text = stringResource(R.string.space_detail_empty_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = LocalWhistlTokens.current.muted,
            textAlign = TextAlign.Center,
        )
    }
}

/**
 * One agent of the space: its name, its address in monospace, and its status on a line of its own.
 *
 * @param agent the agent.
 * @param onOpen called when the row is tapped.
 */
@Composable
private fun AgentRowView(agent: DetailAgent, onOpen: () -> Unit, onMenu: () -> Unit) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(detailAgentTag(agent.address))
            .clickable(role = Role.Button, onClick = onOpen),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(
                modifier = Modifier.weight(1f).padding(start = 14.dp, top = 12.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                // A pin has to be visible, not only felt in the order (0.5.1).
                if (agent.pinned) {
                    Icon(
                        painter = painterResource(R.drawable.ic_pin),
                        contentDescription = stringResource(R.string.agents_pinned),
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                }
                Text(
                    text = agent.name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = agent.address,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = WhistlMono,
                color = LocalWhistlTokens.current.muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            StatusLabel(
                label = stringResource(agentLabelRes(live = agent.live, waiting = agent.waiting, status = agent.status)),
                color = statusColor(agent.status, agent.live),
            )
            }
            IconButton(onClick = onMenu, modifier = Modifier.size(48.dp)) {
                Icon(
                    imageVector = Icons.Filled.MoreVert,
                    contentDescription = stringResource(R.string.agents_row_menu),
                )
            }
        }
    }
}

/**
 * The New agent button. It is off while the machine is offline or the folder is not resolved; off, it does nothing, and its
 * description says why. It is the one extended FAB in the app: the label says what the picker will start (SPEC §2.3, §3).
 *
 * @param ui the button's state.
 * @param machineName the machine's name, for the offline reason.
 * @param onClick called when it is on and tapped.
 * @param modifier the modifier for the button.
 */
@Composable
private fun NewAgentButton(ui: NewAgentUi, machineName: String, onClick: () -> Unit, modifier: Modifier) {
    // Only a blocked button needs words of its own: the visible label already names the enabled one.
    val blockDescription = when (val block = ui.block) {
        null -> null
        NewAgentBlock.MachineOffline -> stringResource(R.string.new_agent_off_machine, machineName)
        is NewAgentBlock.Folder -> when (block.state) {
            FolderState.None -> stringResource(R.string.new_agent_off_folder_missing)
            FolderState.NotChecked -> stringResource(R.string.new_agent_off_folder_unchecked)
            else -> stringResource(R.string.new_agent_off_folder)
        }
    }
    val tokens = LocalWhistlTokens.current
    ExtendedFloatingActionButton(
        onClick = { if (ui.enabled) onClick() },
        containerColor = if (ui.enabled) MaterialTheme.colorScheme.primary else tokens.field,
        contentColor = if (ui.enabled) MaterialTheme.colorScheme.onPrimary else tokens.muted,
        modifier = modifier.testTag(NEW_AGENT_TAG).semantics {
            blockDescription?.let { contentDescription = it }
            if (!ui.enabled) disabled()
        },
    ) {
        Icon(Icons.Default.Add, contentDescription = null)
        Spacer(Modifier.width(8.dp))
        Text(stringResource(R.string.new_agent))
    }
}

/**
 * The picker: the agents installed on the machine, then Terminal (the machine's shell). It has no text box (SPEC §2.3).
 *
 * @param picker the picker's state.
 * @param machineName the machine's name, for the section title.
 * @param onChoose called with the choice the user made.
 * @param onDismiss called when the sheet closes.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PickerSheet(
    picker: PickerUi,
    machineName: String,
    onChoose: (StartChoice) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(dragHandle = { SheetDragHandle() }, onDismissRequest = onDismiss, modifier = Modifier.testTag(PICKER_SHEET_TAG)) {
        Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = stringResource(R.string.new_agent),
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.semantics { heading() },
            )
            val installed = picker.choices.filterIsInstance<StartChoice.Known>()
            Text(
                text = if (installed.isEmpty()) {
                    stringResource(R.string.machine_none_installed)
                } else {
                    stringResource(R.string.picker_installed, machineName)
                },
                style = MaterialTheme.typography.labelLarge,
                color = LocalWhistlTokens.current.muted,
            )
            picker.choices.forEach { choice ->
                when (choice) {
                    is StartChoice.Known -> ChoiceRow(
                        title = choice.agent.displayName,
                        subtitle = null,
                        icon = Icons.Filled.PlayArrow,
                        tag = pickerAgentTag(choice.agent.id),
                        enabled = !picker.starting,
                        onClick = { onChoose(choice) },
                    )

                    StartChoice.Terminal -> ChoiceRow(
                        title = stringResource(R.string.picker_terminal),
                        subtitle = stringResource(R.string.picker_terminal_sub),
                        icon = TerminalModeIcon,
                        tag = PICKER_TERMINAL_TAG,
                        enabled = !picker.starting,
                        onClick = { onChoose(StartChoice.Terminal) },
                    )
                }
            }
            if (picker.starting) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    Text(
                        text = stringResource(R.string.picker_starting),
                        style = MaterialTheme.typography.bodyMedium,
                        color = LocalWhistlTokens.current.muted,
                    )
                }
            }
            picker.problem?.let { problem ->
                Text(
                    text = stringResource(startProblemRes(problem)),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            Spacer(Modifier.size(16.dp))
        }
    }
}

/**
 * One choice of the picker: a decorative leading icon, its title, an optional line under it, and a 48 dp touch target.
 *
 * @param title the choice's title.
 * @param subtitle the line under the title, or `null`.
 * @param icon decorative leading icon for the choice.
 * @param tag the test tag.
 * @param enabled whether it can be tapped.
 * @param onClick called when tapped.
 */
@Composable
private fun ChoiceRow(
    title: String,
    subtitle: String?,
    icon: ImageVector,
    tag: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val contentColor = if (enabled) MaterialTheme.colorScheme.onSurface else LocalWhistlTokens.current.muted
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = MinTouchTarget)
            .testTag(tag)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = contentColor,
            modifier = Modifier.size(SHEET_ROW_ICON_SIZE),
        )
        Spacer(Modifier.width(12.dp))
        Column(verticalArrangement = Arrangement.Center) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
                color = contentColor,
            )
            if (subtitle != null) {
                Text(text = subtitle, style = MaterialTheme.typography.bodySmall, color = LocalWhistlTokens.current.muted)
            }
        }
    }
}

/**
 * The message for a start that did not happen.
 *
 * @param problem the problem.
 * @return the string resource.
 */
fun startProblemRes(problem: StartProblem): Int = when (problem) {
    StartProblem.CouldNotStart -> R.string.start_could_not
    StartProblem.MachineOffline -> R.string.start_offline
    StartProblem.UnknownSpace -> R.string.start_unknown_space
    is StartProblem.FolderUnavailable -> problem.reason?.let(::unresolvedTextRes) ?: R.string.space_folder_not_checked
}
