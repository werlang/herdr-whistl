package io.github.werlang.whistl.ui.spaces

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.werlang.whistl.data.AgentsRepository
import io.github.werlang.whistl.data.ConnectionState
import io.github.werlang.whistl.data.DEFAULT_FOLDER
import io.github.werlang.whistl.data.ExecFolderBrowser
import io.github.werlang.whistl.data.FolderBrowser
import io.github.werlang.whistl.data.FolderListing
import io.github.werlang.whistl.data.FolderProblem
import io.github.werlang.whistl.data.FolderResolution
import io.github.werlang.whistl.data.MachineAgent
import io.github.werlang.whistl.data.MachineSpaces
import io.github.werlang.whistl.data.MachinesRepository
import io.github.werlang.whistl.data.SettingsRepository
import io.github.werlang.whistl.data.SpaceField
import io.github.werlang.whistl.data.SpaceGitCounts
import io.github.werlang.whistl.data.SpaceGitFolder
import io.github.werlang.whistl.data.SpaceGitProbe
import io.github.werlang.whistl.data.SpaceGitRefresh
import io.github.werlang.whistl.data.SpaceGitStatus
import io.github.werlang.whistl.data.SpaceRecord
import io.github.werlang.whistl.data.SpaceResult
import io.github.werlang.whistl.data.SpaceSort
import io.github.werlang.whistl.data.SpaceSortMode
import io.github.werlang.whistl.data.SpacesRepository
import io.github.werlang.whistl.data.UnresolvableReason
import io.github.werlang.whistl.data.defaultSpaceName
import io.github.werlang.whistl.data.gitFolder
import io.github.werlang.whistl.data.isWaitingForUser
import io.github.werlang.whistl.data.orderSpaces
import io.github.werlang.whistl.data.withLiveTerminal
import io.github.werlang.whistl.domain.AgentStatus
import io.github.werlang.whistl.domain.Clock
import io.github.werlang.whistl.domain.Machine
import io.github.werlang.whistl.domain.Rejection
import io.github.werlang.whistl.domain.TerminalState
import io.github.werlang.whistl.ui.machines.MachineAddress
import io.github.werlang.whistl.ui.machines.MachineIssue
import io.github.werlang.whistl.ui.machines.MachineStatus
import io.github.werlang.whistl.ui.machines.address
import io.github.werlang.whistl.ui.machines.classify
import io.github.werlang.whistl.ui.machines.connectionStates
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * How a space's folder reads on its row (phase 4 decision 1): checked on this connection, not checked on this device yet, or
 * unavailable with the typed reason. A row never says "No space" for a folder it could not check.
 */
sealed interface FolderState {
    /** Checked on the live connection: the folder is a directory hc can enter. */
    data object Resolved : FolderState

    /** The space has no folder recorded (the desktop's `folder: ""`): there is nothing to probe, match by cwd or start in. */
    data object None : FolderState

    /** Not checked on this device yet: the machine has not connected with this folder. */
    data object NotChecked : FolderState

    /**
     * The check failed.
     *
     * @property reason why.
     */
    data class Unavailable(val reason: UnresolvableReason) : FolderState
}

/**
 * The folder state of a space, from its resolution in the repository.
 *
 * @param resolution the resolution, or `null` when the folder has not been checked on this device.
 * @param folder the folder as stored; a blank one is [FolderState.None], never a pending check.
 * @return the state.
 */
fun folderStateOf(resolution: FolderResolution?, folder: String? = null): FolderState {
    if (folder != null && folder.isBlank()) return FolderState.None
    return when (resolution) {
        null -> FolderState.NotChecked
        is FolderResolution.Resolved -> FolderState.Resolved
        is FolderResolution.Unresolvable -> FolderState.Unavailable(resolution.reason)
    }
}

/**
 * One agent of a space, as a dot on its row: its status (the row also names the status in words, so the dot is never the only
 * signal), whether it is live, and whether it waits for the user.
 *
 * @property status the agent's status, or `null` for a plain program.
 * @property live whether the terminal is live.
 * @property waiting whether it waits for the user (`isWaitingForUser`).
 * @property name the terminal's name, as every other surface shows it. The card shows it beside the dot, so the dot is not
 *   the only identity the user has.
 */
data class AgentDot(
    val status: AgentStatus?,
    val live: Boolean,
    val waiting: Boolean,
    val name: String = "",
)

/**
 * A space row (SPEC §2.2).
 *
 * @property machineId the machine.
 * @property spaceId the space.
 * @property name the space's name.
 * @property folder the space's effective folder.
 * @property pinned whether the space is pinned.
 * @property agents one dot per agent of the space.
 * @property waitingCount how many of those agents wait for the user: the waiting badge when it is above zero.
 * @property folderState the folder's state.
 * @property canMoveUp whether Move up can run: the row above is in the same pin section of the same machine.
 * @property canMoveDown whether Move down can run: the row below is in the same pin section of the same machine.
 * @property dimmed whether the row is dimmed: its machine is offline.
 */
data class SpaceRow(
    val machineId: String,
    val spaceId: String,
    val name: String,
    val folder: String,
    val pinned: Boolean,
    val agents: List<AgentDot>,
    val waitingCount: Int,
    val folderState: FolderState,
    val canMoveUp: Boolean,
    val canMoveDown: Boolean,
    val dimmed: Boolean,
)

/**
 * One machine's group of rows, in the order the repository gives them: pinned first, then the user's order.
 *
 * @property machineId the machine.
 * @property name the machine's name.
 * @property address the machine's address, or `null` when the machine is not known.
 * @property offline whether the machine is offline: its rows are dimmed.
 * @property rows the rows.
 * @property machineStatus the machine's connection status: the group's subtitle says it when it is not connected.
 * @property machineIssue the reason, for an error.
 */
data class SpaceGroup(
    val machineId: String,
    val name: String,
    val address: MachineAddress?,
    val offline: Boolean,
    val rows: List<SpaceRow>,
    val machineStatus: MachineStatus = if (offline) MachineStatus.Offline else MachineStatus.Connected,
    val machineIssue: MachineIssue? = null,
)

/**
 * A machine a new space can be created on.
 *
 * @property id the machine.
 * @property name its name.
 * @property address its address.
 * @property offline whether it is offline.
 * @property status its connection status: the radio row says it when it is not connected.
 * @property issue the reason, for an error.
 */
data class MachineChoice(
    val id: String,
    val name: String,
    val address: MachineAddress,
    val offline: Boolean,
    val status: MachineStatus = if (offline) MachineStatus.Offline else MachineStatus.Connected,
    val issue: MachineIssue? = null,
)

/** A typed problem of one field of a space form. The screen maps each to its message. */
enum class SpaceProblem {
    /** The folder is empty. */
    FolderEmpty,

    /** The folder has a NUL or a line break. */
    FolderBad,

    /** The name is empty. */
    NameEmpty,

    /** The name is longer than the limit. */
    NameTooLong,
}

/**
 * The New space sheet (SPEC §2.2).
 *
 * @property machines the machines a space can be created on, in the order the user added them.
 * @property selectedId the machine the space goes to: the one the user picked, else the first machine.
 * @property folder the folder as typed.
 * @property name the name as typed.
 * @property defaultName the name a blank name takes: the folder's last segment, shown as the placeholder.
 * @property folderProblem the folder's problem, after the last Create.
 * @property nameProblem the name's problem, after the last Create.
 * @property machineOffline whether the last Create found the machine offline.
 * @property machineMissing whether the machine the sheet was on is no longer added, so there is nothing to create on.
 */
data class NewSpaceUi(
    val machines: List<MachineChoice>,
    val selectedId: String?,
    val folder: String,
    val name: String,
    val defaultName: String,
    val folderProblem: SpaceProblem?,
    val nameProblem: SpaceProblem?,
    val machineOffline: Boolean,
    val machineMissing: Boolean,
)

/**
 * A space a sheet is about.
 *
 * @property machineId the machine.
 * @property spaceId the space.
 * @property name its name.
 * @property pinned whether it is pinned.
 * @property canMoveUp whether Move up can run.
 * @property canMoveDown whether Move down can run.
 * @property offline whether its machine is offline: its edits cannot be written, so its menu actions are off.
 */
data class SpaceRef(
    val machineId: String,
    val spaceId: String,
    val name: String,
    val pinned: Boolean,
    val canMoveUp: Boolean,
    val canMoveDown: Boolean,
    val offline: Boolean,
)

/**
 * The rename sheet.
 *
 * @property target the space.
 * @property draft the name as typed.
 * @property problem the name's problem, after the last Save.
 */
data class RenameUi(val target: SpaceRef, val draft: String, val problem: SpaceProblem?, val machineOffline: Boolean = false)

/**
 * The close confirmation.
 *
 * @property target the space.
 * @property agentCount how many live agents it has, which the confirmation says will be stopped.
 */
data class CloseUi(val target: SpaceRef, val agentCount: Int)

/**
 * What the Spaces screen shows.
 *
 * @property groups one group per machine, in machine order.
 * @property hasMachines whether any machine is added.
 * @property isEmpty whether no machine holds a space.
 * @property newSpace the New space sheet, or `null` when it is closed.
 * @property menu the row menu's space, or `null`.
 * @property rename the rename sheet, or `null`.
 * @property close the close confirmation, or `null`.
 * @property hasConnectedMachine whether any machine is connected: New space needs one, so the add button and the empty
 *   state's button are off without it.
 * @property sort the device's active order and optional pinned-first partition.
 */
data class SpacesUiState(
    val groups: List<SpaceGroup>,
    val hasMachines: Boolean,
    val isEmpty: Boolean,
    val newSpace: NewSpaceUi?,
    val menu: SpaceRef?,
    val rename: RenameUi?,
    val close: CloseUi?,
    /** The name of the machine the list is filtered to, or `null` when it shows every machine. */
    val filterName: String? = null,
    /** The folder picker, or `null` when it is not open. */
    val folderPicker: FolderPickerUi? = null,
    val hasConnectedMachine: Boolean = false,
    val sort: SpaceSort = SpaceSort(),
)

/**
 * Whether each row of a machine can move up and down: a neighbour counts only when it is in the same pin section, so a move
 * never crosses the pinned boundary (the rule of the repository's `moved()`).
 *
 * @param rows the machine's spaces, in the repository's manual order.
 * @return for each row, whether it can move up and whether it can move down.
 */
fun moveRules(rows: List<SpaceRecord>): List<Pair<Boolean, Boolean>> = rows.mapIndexed { index, row ->
    val up = index > 0 && rows[index - 1].pinned == row.pinned
    val down = index < rows.lastIndex && rows[index + 1].pinned == row.pinned
    up to down
}

/**
 * The form problem a repository rejection stands for.
 *
 * @param field the field the repository rejected.
 * @param reason why.
 * @return the problem.
 */
fun problemOf(field: SpaceField, reason: Rejection): SpaceProblem = when (field) {
    SpaceField.Folder -> if (reason == Rejection.EMPTY) SpaceProblem.FolderEmpty else SpaceProblem.FolderBad
    SpaceField.Name -> if (reason == Rejection.TOO_LONG) SpaceProblem.NameTooLong else SpaceProblem.NameEmpty
}

/** The New space sheet's draft, before it is shown: what the user has typed and the last Create's outcome. */
/**
 * The folder picker (phase 9, SPEC 2.3): where it is, what is inside, and whether the read is still running.
 *
 * @property path the folder being shown, absolute on the machine.
 * @property parent the folder above it, or `null` at the root.
 * @property folders the directories inside it.
 * @property loading whether the read is in flight.
 * @property problem why it could not be read, or `null`.
 */
data class FolderPickerUi(
    val path: String,
    val parent: String?,
    val folders: List<String>,
    val loading: Boolean = false,
    val problem: FolderProblem? = null,
)

private data class NewDraft(
    val selectedId: String? = null,
    val folder: String = "",
    val name: String = "",
    val folderProblem: SpaceProblem? = null,
    val nameProblem: SpaceProblem? = null,
    val machineOffline: Boolean = false,
    val machineMissing: Boolean = false,
)

/** A space identified by its machine and id. */
private data class SpaceKey(val machineId: String, val spaceId: String)

/** The sheets the Spaces screen can have open, and the text in them. */
private data class Sheets(
    val newSpace: NewDraft? = null,
    val menuFor: SpaceKey? = null,
    val renameFor: SpaceKey? = null,
    val renameDraft: String = "",
    val renameProblem: SpaceProblem? = null,
    val renameMachineOffline: Boolean = false,
    val closeFor: SpaceKey? = null,
    val folderPicker: FolderPickerUi? = null,
)

/**
 * The Spaces screen (SPEC §2.2): each machine's spaces, their display order and row actions, and the space-edit sheets.
 *
 * The repository supplies the manual order. Other modes reorder only the rows in each machine group.
 *
 * @param spaces the spaces of each machine, and their edits.
 * @param agents the agents, for each row's dots and the close count.
 * @param machines the added machines, for the New space choices and each group's name.
 * @param settings device-only Spaces sort preferences.
 * @param clock monotonic time for the per-machine Git cache.
 */
class SpacesViewModel(
    private val spaces: SpacesRepository,
    private val agents: AgentsRepository,
    private val machines: MachinesRepository,
    private val machineFilter: StateFlow<String?> = MutableStateFlow(null),
    private val browser: FolderBrowser = ExecFolderBrowser(machines),
    private val settings: SettingsRepository,
    clock: Clock,
) : ViewModel() {
    private val sheets = MutableStateFlow(Sheets())

    /** Every machine's connection state, by id, for the group subtitles and the New space choices. */
    private val connections = machines.connectionStates()

    /** The machine list and their states together: the group names and the New space choices read both. */
    private val machineStates = combine(machines.machines(), connections, ::Pair)

    private val sort = settings.settings.map { it.spacesSort }.distinctUntilChanged()
    private val sortLocale = MutableStateFlow(Locale.getDefault())
    private val gitStatus = SpaceGitStatus(SpaceGitProbe(machines), clock)
    private val gitRefresh = MutableStateFlow<Long?>(null)
    private var refreshGeneration = 0L

    private data class Ordering(
        val sort: SpaceSort,
        val locale: Locale,
        val git: Map<String, Map<SpaceGitFolder, SpaceGitCounts>>,
    )

    private val ordering = combine(sort, sortLocale, gitStatus.values, ::Ordering)

    init {
        // Filtered destinations request only the group they show. Repository and connection flows can publish at
        // different times on reconnect, so a machine is eligible only when both know it is online.
        val gitMode = sort.map { it.mode.usesGit }.distinctUntilChanged()
        val requests = combine(
            spaces.groups(), connections, machineFilter, gitRefresh, gitMode,
        ) { groups, states, filter, generation, usesGit ->
            val targets = if (generation == null || !usesGit) emptyMap() else groups
                .filter { !it.offline && states[it.machineId] is ConnectionState.Connected }
                .filter { filter == null || it.machineId == filter }
                .mapNotNull { group ->
                    val folders = group.spaces.filter { it.folder.isNotBlank() }.mapTo(mutableSetOf()) { it.gitFolder() }
                    folders.takeIf { it.isNotEmpty() }?.let { group.machineId to it }
                }.toMap()
            SpaceGitRefresh(generation, targets)
        }
        viewModelScope.launch { gitStatus.observe(requests) }
    }

    /** The screen's state. */
    val state: StateFlow<SpacesUiState> = combine(
        combine(spaces.groups(), agents.agents, ::Pair),
        machineStates,
        sheets,
        machineFilter,
        ordering,
    ) { (groups, agentList), (machineList, states), open, filter, order ->
        build(groups, agentList.withLiveTerminal(), machineList, states, open, filter, order)
    }.stateIn(
        viewModelScope,
        SharingStarted.Eagerly,
        SpacesUiState(emptyList(), false, true, null, null, null, null, sort = settings.settings.value.spacesSort),
    )

    /** Saves the sort choice on this device. */
    fun setSortMode(mode: SpaceSortMode) = settings.setSpacesSortMode(mode)

    /** The manual order does not use the optional pinned-first partition. */
    fun setPinnedFirst(pinnedFirst: Boolean) {
        if (settings.settings.value.spacesSort.mode != SpaceSortMode.Manual) settings.setSpacesPinnedFirst(pinnedFirst)
    }

    /** Uses the locale of the currently rendered app for name collation. */
    fun setSortLocale(locale: Locale) {
        sortLocale.value = locale
    }

    /** Screen entry makes the visible, connected groups eligible for a Git refresh. */
    fun enterScreen() {
        gitRefresh.value = ++refreshGeneration
    }

    /** Leaving the screen stops Git reads and retains the last snapshots in this model. */
    fun leaveScreen() {
        gitRefresh.value = null
    }

    /** Refreshes the visible groups in a Git sort, subject to the machine's cache lifetime. */
    fun refreshGit() {
        if (gitRefresh.value != null && settings.settings.value.spacesSort.mode.usesGit) {
            gitRefresh.value = ++refreshGeneration
        }
    }

    /**
     * Opens the folder picker at the new space's machine home (phase 9, SPEC 2.3). Nothing happens when the sheet is
     * closed or the machine is not chosen.
     */
    fun browseFolder() {
        // The sheet starts with no machine chosen: browsing falls back to the first one, which is what the list shows.
        val machineId = machineForPicker() ?: return openFolderProblem(FolderProblem.Offline)
        sheets.value = sheets.value.copy(folderPicker = FolderPickerUi("", null, emptyList(), loading = true))
        viewModelScope.launch { show(browser.home(machineId)) }
    }

    /**
     * @param name a folder inside the one being shown.
     */
    fun folderDown(name: String) {
        val machineId = machineForPicker() ?: return
        val path = sheets.value.folderPicker?.path ?: return
        val next = if (path.endsWith("/")) path + name else "$path/$name" // i18n-ok: a path on the machine, never UI copy
        sheets.value = sheets.value.copy(folderPicker = FolderPickerUi(next, null, emptyList(), loading = true))
        viewModelScope.launch { show(browser.list(machineId, next)) }
    }

    /** Goes up one folder. */
    fun folderUp() {
        val machineId = machineForPicker() ?: return
        val parent = sheets.value.folderPicker?.parent ?: return
        sheets.value = sheets.value.copy(folderPicker = FolderPickerUi(parent, null, emptyList(), loading = true))
        viewModelScope.launch { show(browser.list(machineId, parent)) }
    }

    /** Closes the picker without choosing anything. */
    fun closeFolderPicker() {
        sheets.value = sheets.value.copy(folderPicker = null)
    }

    /** Takes the folder being shown as the new space's folder. */
    fun useFolder() {
        val listing = sheets.value.folderPicker ?: return
        val draft = sheets.value.newSpace ?: return
        if (listing.loading || listing.problem != null) return
        sheets.value = sheets.value.copy(
            newSpace = draft.copy(folder = listing.path, folderProblem = null),
            folderPicker = null,
        )
    }

    /**
     * The machine the picker reads: the one chosen in the sheet, otherwise the first one, read from the machines
     * themselves so a sheet that has not emitted its first state yet cannot leave the button doing nothing (0.5.2).
     */
    private fun machineForPicker(): String? =
        sheets.value.newSpace?.selectedId
            ?: state.value.newSpace?.selectedId
            ?: state.value.newSpace?.machines?.firstOrNull()?.id
            ?: machines.machines().value.firstOrNull()?.id

    /** Opens the picker already saying why it cannot read anything, instead of a button that does nothing. */
    private fun openFolderProblem(problem: FolderProblem) {
        if (sheets.value.newSpace == null) return
        sheets.value = sheets.value.copy(folderPicker = FolderPickerUi("", null, emptyList(), problem = problem))
    }

    private fun show(listing: FolderListing) {
        sheets.value = sheets.value.copy(
            folderPicker = FolderPickerUi(
                path = listing.path,
                parent = listing.parent,
                folders = listing.folders,
                problem = listing.problem,
            ),
        )
    }

    /** Opens the New space sheet, with the first machine as the one the space goes to. Nothing happens while no machine is
     * connected: a space can only be created where one is (the add button and the empty state's button are off then). */
    fun openNewSpace() {
        if (!state.value.hasConnectedMachine) return
        sheets.value = sheets.value.copy(newSpace = NewDraft())
    }

    /** Closes the New space sheet. */
    fun closeNewSpace() {
        sheets.value = sheets.value.copy(newSpace = null)
    }

    /**
     * Picks the machine the new space goes to.
     *
     * @param id the machine.
     */
    fun pickMachine(id: String) = editNewSpace { it.copy(selectedId = id, machineOffline = false, machineMissing = false) }

    /**
     * The folder field changed.
     *
     * @param text the folder typed.
     */
    fun editFolder(text: String) = editNewSpace { it.copy(folder = text, folderProblem = null, machineOffline = false) }

    /**
     * The name field changed.
     *
     * @param text the name typed.
     */
    fun editName(text: String) = editNewSpace { it.copy(name = text, nameProblem = null) }

    /**
     * Creates the space on the chosen machine. A blank folder is `~` and a blank name is the folder's last segment, both as the
     * repository defines them. A rejection shows under its field; a machine that is offline is reported in the sheet.
     */
    fun createSpace() {
        val draft = sheets.value.newSpace ?: return
        val machineId = draft.selectedId ?: state.value.newSpace?.selectedId
        if (machineId == null) {
            // The machine was removed while the sheet was open: there is nothing to create on. The sheet says so and stays open.
            editNewSpace { it.copy(machineMissing = true) }
            return
        }
        viewModelScope.launch {
            when (val result = spaces.create(machineId, draft.folder, draft.name)) {
                is SpaceResult.Done -> sheets.value = sheets.value.copy(newSpace = null)
                is SpaceResult.Rejected -> editNewSpace {
                    if (result.field == SpaceField.Folder) {
                        it.copy(folderProblem = problemOf(result.field, result.reason), nameProblem = null)
                    } else {
                        it.copy(nameProblem = problemOf(result.field, result.reason), folderProblem = null)
                    }
                }

                SpaceResult.MachineOffline -> {
                    // A machine that is no longer added has no lease, so the repository reports it as offline too. It is gone, not
                    // offline, and the sheet must say so (p7r8 item 5).
                    val stillAdded = machines.machines().value.any { it.id == machineId }
                    editNewSpace { if (stillAdded) it.copy(machineOffline = true) else it.copy(machineMissing = true) }
                }
                is SpaceResult.UnknownSpace -> editNewSpace { it.copy(machineMissing = true) }
            }
        }
    }

    /**
     * Opens the row menu of a space.
     *
     * @param machineId the machine.
     * @param spaceId the space.
     */
    fun openMenu(machineId: String, spaceId: String) {
        sheets.value = sheets.value.copy(menuFor = SpaceKey(machineId, spaceId))
    }

    /** Closes the row menu. */
    fun closeMenu() {
        sheets.value = sheets.value.copy(menuFor = null)
    }

    /** Pins the menu's space, or unpins it, and closes the menu. */
    fun togglePin() {
        val key = sheets.value.menuFor ?: return
        val ref = refOf(key) ?: return
        if (ref.offline) return
        sheets.value = sheets.value.copy(menuFor = null)
        viewModelScope.launch { spaces.setPinned(key.machineId, key.spaceId, !ref.pinned) }
    }

    /** Moves the menu's space up within its pin section, and closes the menu. Nothing moves at the edge. */
    fun moveUp() = move(up = true)

    /** Moves the menu's space down within its pin section, and closes the menu. Nothing moves at the edge. */
    fun moveDown() = move(up = false)

    /** Opens the rename sheet for the menu's space, with its current name. */
    fun askRename() {
        val key = sheets.value.menuFor ?: return
        val ref = refOf(key) ?: return
        if (ref.offline) return
        sheets.value = sheets.value.copy(
            menuFor = null,
            renameFor = key,
            renameDraft = ref.name,
            renameProblem = null,
            renameMachineOffline = false,
        )
    }

    /**
     * The rename field changed.
     *
     * @param text the name typed.
     */
    fun editRename(text: String) {
        sheets.value = sheets.value.copy(renameDraft = text, renameProblem = null, renameMachineOffline = false)
    }

    /** Saves the new name. A rejected name shows under the field and nothing is written. */
    fun confirmRename() {
        val open = sheets.value
        val key = open.renameFor ?: return
        viewModelScope.launch {
            when (val result = spaces.rename(key.machineId, key.spaceId, open.renameDraft)) {
                is SpaceResult.Done -> sheets.value = sheets.value.copy(renameFor = null, renameProblem = null)
                is SpaceResult.Rejected -> sheets.value = sheets.value.copy(renameProblem = problemOf(result.field, result.reason))
                // Offline: nothing was written. The sheet stays open, so the user can cancel, and it says why (phase 7 r6, row 14).
                SpaceResult.MachineOffline -> sheets.value = sheets.value.copy(renameMachineOffline = true)

                is SpaceResult.UnknownSpace -> sheets.value = sheets.value.copy(renameFor = null)
            }
        }
    }

    /** Closes the rename sheet without saving. */
    fun cancelRename() {
        sheets.value = sheets.value.copy(renameFor = null, renameProblem = null, renameMachineOffline = false)
    }

    /** Opens the close confirmation for the menu's space. */
    fun askClose() {
        val key = sheets.value.menuFor ?: return
        val ref = refOf(key) ?: return
        if (ref.offline) return
        sheets.value = sheets.value.copy(menuFor = null, closeFor = key)
    }

    /** Closes the space: its live agents are stopped, then it leaves the document. */
    fun confirmClose() {
        val key = sheets.value.closeFor ?: return
        sheets.value = sheets.value.copy(closeFor = null)
        viewModelScope.launch { spaces.close(key.machineId, key.spaceId) }
    }

    /** Keeps the space: the confirmation closes. */
    fun cancelClose() {
        sheets.value = sheets.value.copy(closeFor = null)
    }

    /** Rechecks the preference before writing in case the menu was open while the order changed. */
    private fun move(up: Boolean) {
        if (settings.settings.value.spacesSort.mode != SpaceSortMode.Manual) return
        val key = sheets.value.menuFor ?: return
        val ref = refOf(key) ?: return
        val allowed = if (up) ref.canMoveUp else ref.canMoveDown
        if (ref.offline || !allowed) return
        sheets.value = sheets.value.copy(menuFor = null)
        viewModelScope.launch {
            if (up) spaces.moveUp(key.machineId, key.spaceId) else spaces.moveDown(key.machineId, key.spaceId)
        }
    }

    private fun editNewSpace(change: (NewDraft) -> NewDraft) {
        val current = sheets.value.newSpace ?: return
        sheets.value = sheets.value.copy(newSpace = change(current))
    }

    /** The row of a space in the current state, as a sheet's target. */
    private fun refOf(key: SpaceKey): SpaceRef? {
        for (group in state.value.groups) {
            if (group.machineId != key.machineId) continue
            val row = group.rows.firstOrNull { it.spaceId == key.spaceId } ?: continue
            return SpaceRef(row.machineId, row.spaceId, row.name, row.pinned, row.canMoveUp, row.canMoveDown, row.dimmed)
        }
        return null
    }

    /** Builds screen state with one consistent sort preference and Git snapshot for all visible groups. */
    private fun build(
        groups: List<MachineSpaces>,
        agentList: List<MachineAgent>,
        machineList: List<Machine>,
        connections: Map<String, ConnectionState>,
        open: Sheets,
        filter: String?,
        ordering: Ordering,
    ): SpacesUiState {
        // The filter only hides groups: counts, menus and the machine picker keep working on every machine.
        val shown = groups.filter { filter == null || it.machineId == filter }
        val groupUi = shown.map { group -> groupOf(group, agentList, machineList, connections, ordering) }
        val choices = machineList.map { machine ->
            val offline = groups.firstOrNull { it.machineId == machine.id }?.offline ?: true
            val (status, issue) = connections[machine.id]?.let(::classify)
                ?: (if (offline) MachineStatus.Offline else MachineStatus.Connected) to null
            MachineChoice(
                id = machine.id,
                name = machine.name,
                address = machine.address(),
                offline = offline,
                status = status,
                issue = issue,
            )
        }
        val rowsByKey = groupUi.flatMap { it.rows }.associateBy { SpaceKey(it.machineId, it.spaceId) }
        fun refFor(key: SpaceKey?): SpaceRef? = key?.let { rowsByKey[it] }?.let {
            SpaceRef(it.machineId, it.spaceId, it.name, it.pinned, it.canMoveUp, it.canMoveDown, it.dimmed)
        }
        val menuRef = refFor(open.menuFor)
        val renameRef = refFor(open.renameFor)
        val closeRef = refFor(open.closeFor)
        return SpacesUiState(
            groups = groupUi,
            hasMachines = machineList.isNotEmpty(),
            isEmpty = groupUi.all { it.rows.isEmpty() },
            hasConnectedMachine = choices.any { it.status == MachineStatus.Connected },
            sort = ordering.sort,
            filterName = filter?.let { id -> machineList.firstOrNull { it.id == id }?.name ?: id },
            newSpace = open.newSpace?.let { newSpaceUi(it, choices) },
            menu = menuRef,
            rename = renameRef?.let { RenameUi(it, open.renameDraft, open.renameProblem, open.renameMachineOffline) },
            folderPicker = open.folderPicker,
            close = closeRef?.let { ref ->
                val live = agentList.count { it.machineId == ref.machineId && it.spaceId == ref.spaceId && it.agent.terminal.state == TerminalState.Live }
                CloseUi(ref, live)
            },
        )
    }

    /** Builds one flat machine group. Only manual rows can inherit the repository's move rules. */
    private fun groupOf(
        group: MachineSpaces,
        agentList: List<MachineAgent>,
        machineList: List<Machine>,
        connections: Map<String, ConnectionState>,
        ordering: Ordering,
    ): SpaceGroup {
        val machine = machineList.firstOrNull { it.id == group.machineId }
        val agentsBySpace = agentList.filter { it.machineId == group.machineId }.groupBy { it.spaceId }
        val rules = if (ordering.sort.mode == SpaceSortMode.Manual) moveRules(group.spaces) else emptyList()
        val displayed = orderSpaces(
            group.spaces, ordering.sort, ordering.locale, agentsBySpace, ordering.git[group.machineId].orEmpty(),
        )
        val (status, issue) = connections[group.machineId]?.let(::classify)
            ?: (if (group.offline) MachineStatus.Offline else MachineStatus.Connected) to null
        return SpaceGroup(
            machineId = group.machineId,
            name = machine?.name ?: group.machineId,
            address = machine?.address(),
            offline = group.offline,
            machineStatus = status,
            machineIssue = issue,
            rows = displayed.mapIndexed { index, space ->
                val mine = agentsBySpace[space.id].orEmpty()
                SpaceRow(
                    machineId = group.machineId,
                    spaceId = space.id,
                    name = space.name,
                    folder = space.folder,
                    pinned = space.pinned,
                    agents = mine.map { agent ->
                        val terminal = agent.agent.terminal
                        AgentDot(
                            status = terminal.status,
                            live = terminal.state == TerminalState.Live,
                            waiting = terminal.isWaitingForUser(),
                            name = agent.displayName,
                        )
                    },
                    waitingCount = mine.count { it.agent.terminal.isWaitingForUser() },
                    folderState = folderStateOf(group.resolutionOf(space), space.folder),
                    canMoveUp = rules.getOrNull(index)?.first == true,
                    canMoveDown = rules.getOrNull(index)?.second == true,
                    dimmed = group.offline,
                )
            },
        )
    }

    private fun newSpaceUi(draft: NewDraft, choices: List<MachineChoice>): NewSpaceUi = NewSpaceUi(
        machines = choices,
        selectedId = draft.selectedId ?: choices.firstOrNull()?.id,
        folder = draft.folder,
        name = draft.name,
        defaultName = defaultSpaceName(draft.folder.ifBlank { DEFAULT_FOLDER }),
        folderProblem = draft.folderProblem,
        nameProblem = draft.nameProblem,
        machineOffline = draft.machineOffline,
        machineMissing = draft.machineMissing,
    )
}
