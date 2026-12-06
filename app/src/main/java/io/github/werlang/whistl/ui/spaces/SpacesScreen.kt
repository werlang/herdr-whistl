package io.github.werlang.whistl.ui.spaces

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.werlang.whistl.R
import io.github.werlang.whistl.data.SpaceSortMode
import io.github.werlang.whistl.ui.agentLabelRes
import io.github.werlang.whistl.ui.components.MiddleEllipsisPath
import io.github.werlang.whistl.ui.components.MinTouchTarget
import io.github.werlang.whistl.ui.components.machineStatusColor
import io.github.werlang.whistl.ui.components.machineStatusLabelRes
import io.github.werlang.whistl.ui.components.whistlButtonColors
import io.github.werlang.whistl.ui.machines.MachineStatus
import io.github.werlang.whistl.ui.machines.text
import io.github.werlang.whistl.ui.statusColor
import io.github.werlang.whistl.ui.theme.AppMark
import io.github.werlang.whistl.ui.theme.LocalWhistlTokens
import io.github.werlang.whistl.ui.theme.WhistlMono

/** The test tag of the Spaces list. */
const val SPACES_LIST_TAG: String = "spaces-list"

/** The test tag of the notice that says New space needs a connected machine. */
const val SPACES_OFFLINE_NOTICE_TAG: String = "spaces-offline-notice"

/**
 * The test tag of one space row: `space-row-<machine>-<space>`.
 *
 * @param machineId the machine.
 * @param spaceId the space.
 * @return the tag.
 */
fun spaceRowTag(machineId: String, spaceId: String): String = "space-row-$machineId-$spaceId" // i18n-ok: test tag, never shown

/**
 * The Spaces list (SPEC §2.2): one group per machine, in the chosen sort order. A row shows its name, one dot per
 * agent (each named in words), the waiting badge, `N agents · folder`, and the folder's state. A group whose machine is not
 * connected names the machine's real state, and its rows are dimmed; they still open. With no connected machine, a notice says
 * New space needs one, and the empty state's button is off.
 *
 * @param state the groups and whether there is any space.
 * @param onOpen called with the machine and the space when a row is tapped.
 * @param onMenu called with the machine and the space when a row's options button is tapped.
 * @param onAdd called to open the New space sheet: the empty state's button, which does what the add button does.
 * @param onSortMode chooses how to order each group.
 * @param onPinnedFirst toggles the pinned partition in non-manual modes.
 * @param onRefreshGit requests fresh Git sort counts.
 * @param modifier the modifier for the screen.
 */
@Composable
fun SpacesScreen(
    state: SpacesUiState,
    onOpen: (machineId: String, spaceId: String) -> Unit,
    onMenu: (machineId: String, spaceId: String) -> Unit,
    onAdd: () -> Unit = {},
    onClearFilter: () -> Unit = {},
    onSortMode: (SpaceSortMode) -> Unit = {},
    onPinnedFirst: (Boolean) -> Unit = {},
    onRefreshGit: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AppMark()
            Spacer(Modifier.width(10.dp))
            // The brand name is Machines' alone (SPEC §2): this screen carries its own title.
            Text(
                text = stringResource(R.string.destination_spaces),
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f).semantics { heading() },
            )
            if (state.sort.mode.usesGit) {
                IconButton(
                    onClick = onRefreshGit,
                    enabled = state.groups.any { group -> !group.offline && group.rows.any { it.folder.isNotBlank() } },
                    modifier = Modifier.size(MinTouchTarget),
                ) {
                    Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.spaces_sort_refresh_git))
                }
                Spacer(Modifier.width(8.dp))
            }
            SpacesSortMenu(state.sort, onSortMode, onPinnedFirst)
        }
        // A space can only be created on a connected machine: without one, the screen says so before the list, so the
        // disabled add button is not a dead end (SPEC §2.2).
        if (!state.hasConnectedMachine) {
            OfflineNewSpaceNotice()
        }
        // Reached by tapping a machine: the list shows only that machine until the filter is cleared (SPEC §2.2).
        state.filterName?.let { name ->
            FilterBanner(name = name, onClear = onClearFilter)
        }
        LazyColumn(
            modifier = Modifier.testTag(SPACES_LIST_TAG),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 88.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            state.groups.forEach { group ->
                item(key = "header-${group.machineId}") { // i18n-ok: lazy-list key, never shown
                    GroupHeader(group)
                }
                // Unfiltered and empty, the card at the end says it once: the groups do not repeat it (SPEC §2.2).
                if (group.rows.isEmpty() && !(state.isEmpty && state.filterName == null)) {
                    item(key = "empty-${group.machineId}") { // i18n-ok: lazy-list key, never shown
                        Text(
                            text = stringResource(R.string.spaces_empty_title),
                            style = MaterialTheme.typography.bodyMedium,
                            color = LocalWhistlTokens.current.muted,
                            modifier = Modifier.padding(start = 4.dp, top = 2.dp, bottom = 6.dp),
                        )
                    }
                }
                items(
                    items = group.rows,
                    key = { row -> "${group.machineId}/${row.spaceId}" }, // i18n-ok: lazy-list key, never shown
                ) { row ->
                    SpaceRowView(row = row, onOpen = { onOpen(row.machineId, row.spaceId) }, onMenu = { onMenu(row.machineId, row.spaceId) })
                }
            }
            // Unfiltered and empty, the message belongs under the machines it is about, not over them (0.5.1).
            if (state.isEmpty && state.filterName == null) {
                item {
                    EmptySpaces(
                        canAdd = state.hasConnectedMachine,
                        onAdd = onAdd,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
        }
    }
}

/**
 * The notice under the header, with no connected machine: New space needs one (SPEC §2.2). It gives the add button's disabled
 * state a reason on screen, not only in its description.
 */
@Composable
private fun OfflineNewSpaceNotice() {
    val tokens = LocalWhistlTokens.current
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, bottom = 10.dp)
            .testTag(SPACES_OFFLINE_NOTICE_TAG),
        shape = RoundedCornerShape(12.dp),
        color = tokens.field,
    ) {
        Text(
            text = stringResource(R.string.spaces_new_requires_connected_machine),
            style = MaterialTheme.typography.bodyMedium,
            color = tokens.muted,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
        )
    }
}

/**
 * The empty state: a bordered box with the title, the hint and the button that opens New space (SPEC §2.2). The button is off
 * while no machine is connected, the same rule as the add button.
 *
 * @param canAdd whether a machine is connected, so New space can create one.
 * @param onAdd called when the New space button is tapped.
 * @param modifier the modifier for the box.
 */
@Composable
private fun EmptySpaces(canAdd: Boolean, onAdd: () -> Unit, modifier: Modifier) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .border(BorderStroke(1.dp, LocalWhistlTokens.current.field), RoundedCornerShape(14.dp))
            .padding(horizontal = 18.dp, vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = stringResource(R.string.spaces_empty_title),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
        )
        Text(
            text = stringResource(R.string.spaces_empty_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = LocalWhistlTokens.current.muted,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(6.dp))
        Button(
            onClick = onAdd,
            enabled = canAdd,
            colors = whistlButtonColors(),
            modifier = Modifier.heightIn(min = MinTouchTarget),
        ) {
            Text(stringResource(R.string.space_new_title))
        }
    }
}

/**
 * A group's header: the machine's name and address, and its real state when it is not connected.
 *
 * @param group the group.
 */
@Composable
private fun GroupHeader(group: SpaceGroup) {
    val muted = LocalWhistlTokens.current.muted
    Column(modifier = Modifier.padding(top = 6.dp, bottom = 2.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = group.name,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                // The status is measured first and keeps its words; a long machine name gives way, as on a machine card.
                modifier = Modifier.weight(1f, fill = false),
            )
            if (group.offline || group.machineStatus != MachineStatus.Connected) {
                Text(
                    text = stringResource(machineStatusLabelRes(group.machineStatus, group.machineIssue)),
                    style = MaterialTheme.typography.bodySmall,
                    color = machineStatusColor(group.machineStatus, group.machineIssue),
                )
            }
        }
        group.address?.let { address ->
            Text(
                text = address.text(),
                style = MaterialTheme.typography.bodySmall,
                fontFamily = WhistlMono,
                color = muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * One space row. The whole row opens the Space detail; its options button, 48 dp wide, opens the row menu. A dimmed row (its
 * machine is offline) is drawn faint but still tappable.
 *
 * @param row the row.
 * @param onOpen called when the row is tapped.
 * @param onMenu called when the options button is tapped.
 */
@Composable
private fun SpaceRowView(row: SpaceRow, onOpen: () -> Unit, onMenu: () -> Unit) {
    val tokens = LocalWhistlTokens.current
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(spaceRowTag(row.machineId, row.spaceId))
            .clickable(role = Role.Button, onClick = onOpen)
            .then(if (row.dimmed) Modifier.alpha(0.5f) else Modifier),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(verticalAlignment = Alignment.Top) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 14.dp, top = 14.dp, bottom = 14.dp, end = 6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = row.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (row.pinned) {
                        Text(
                            text = stringResource(R.string.spaces_pinned),
                            style = MaterialTheme.typography.labelSmall,
                            color = tokens.muted,
                        )
                    }
                    if (row.waitingCount > 0) {
                        WaitingBadge()
                    }
                }
                AgentDots(row.agents)
                if (row.folder.isBlank()) {
                    // No folder to show: the count stands alone, and there is no invented "not checked yet" line.
                    Text(
                        text = pluralStringResource(R.plurals.space_agents_count, row.agents.size, row.agents.size),
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.muted,
                        maxLines = 1,
                    )
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = stringResource(
                                R.string.spaces_summary,
                                pluralStringResource(R.plurals.space_agents_count, row.agents.size, row.agents.size),
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = tokens.muted,
                            maxLines = 1,
                        )
                        Spacer(Modifier.width(4.dp))
                        MiddleEllipsisPath(
                            path = row.folder,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = WhistlMono),
                            color = tokens.muted,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    FolderLine(row.folderState)
                }
            }
            IconButton(onClick = onMenu, modifier = Modifier.size(width = MinTouchTarget, height = 52.dp)) {
                Icon(
                    Icons.Default.MoreVert,
                    contentDescription = stringResource(R.string.space_options),
                    tint = tokens.muted,
                )
            }
        }
    }
}

/**
 * One dot per agent, each beside the agent's name. The dot is named by its status in words and the row merges both, so the
 * colour is never the only signal and the name is not only visual (SPEC §2.2, §3).
 *
 * @param agents the agents of the space.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AgentDots(agents: List<AgentDot>) {
    if (agents.isEmpty()) return
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        agents.forEach { agent ->
            val label = stringResource(agentLabelRes(live = agent.live, waiting = agent.waiting, status = agent.status))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                modifier = Modifier.semantics(mergeDescendants = true) {},
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(statusColor(agent.status, agent.live))
                        .semantics { contentDescription = label },
                )
                if (agent.name.isNotBlank()) {
                    Text(
                        text = agent.name,
                        style = MaterialTheme.typography.bodySmall,
                        color = LocalWhistlTokens.current.muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/** The waiting badge: a pill with the word, in the blocked colour (SPEC §2.2). */
@Composable
private fun WaitingBadge() {
    val blocked = LocalWhistlTokens.current.blocked
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(blocked.copy(alpha = 0.16f))
            .padding(horizontal = 8.dp, vertical = 2.dp),
    ) {
        Text(
            text = stringResource(R.string.spaces_waiting_badge),
            style = MaterialTheme.typography.labelSmall,
            color = blocked,
        )
    }
}

/**
 * The folder's state on a row: nothing when it is resolved, "not checked yet", or the typed reason it is unavailable.
 *
 * @param state the folder's state.
 */
@Composable
private fun FolderLine(state: FolderState) {
    val text = when (state) {
        FolderState.Resolved, FolderState.None -> return
        FolderState.NotChecked -> stringResource(R.string.space_folder_not_checked)
        is FolderState.Unavailable -> stringResource(unresolvedTextRes(state.reason))
    }
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = if (state is FolderState.Unavailable) MaterialTheme.colorScheme.error else LocalWhistlTokens.current.muted,
    )
}

/**
 * The message for an unavailable folder, by its reason.
 *
 * @param reason the typed reason.
 * @return the string resource.
 */
fun unresolvedTextRes(reason: io.github.werlang.whistl.data.UnresolvableReason): Int = when (reason) {
    io.github.werlang.whistl.data.UnresolvableReason.NotFound -> R.string.space_unresolved_not_found
    io.github.werlang.whistl.data.UnresolvableReason.UnsupportedTilde -> R.string.space_unresolved_unsupported_tilde
    io.github.werlang.whistl.data.UnresolvableReason.Timeout -> R.string.space_unresolved_timeout
    io.github.werlang.whistl.data.UnresolvableReason.BadOutput -> R.string.space_unresolved_bad_output
    io.github.werlang.whistl.data.UnresolvableReason.NoHome -> R.string.space_unresolved_no_home
    io.github.werlang.whistl.data.UnresolvableReason.HomeUnreadable -> R.string.space_unresolved_home_unreadable
    io.github.werlang.whistl.data.UnresolvableReason.Invalid -> R.string.space_unresolved_invalid
}

/**
 * The banner that says the list is filtered to one machine, with the way out (phase 9, SPEC §2.2).
 *
 * @param name the machine's name.
 * @param onClear called when the filter is dropped.
 */
@Composable
private fun FilterBanner(name: String, onClear: () -> Unit) {
    val tokens = LocalWhistlTokens.current
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
        shape = RoundedCornerShape(12.dp),
        color = tokens.field,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 12.dp, end = 4.dp)) {
            Text(
                text = stringResource(R.string.spaces_filter_banner, name),
                style = MaterialTheme.typography.bodySmall,
                color = tokens.muted,
                modifier = Modifier.weight(1f).padding(vertical = 10.dp),
            )
            IconButton(onClick = onClear, modifier = Modifier.size(48.dp)) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = stringResource(R.string.spaces_filter_clear),
                    tint = tokens.dim,
                )
            }
        }
    }
}
