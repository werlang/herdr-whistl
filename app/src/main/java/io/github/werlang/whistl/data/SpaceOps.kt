package io.github.werlang.whistl.data

import io.github.werlang.whistl.domain.Agent
import io.github.werlang.whistl.domain.Terminal
import io.github.werlang.whistl.domain.TerminalState

/**
 * Pure rules for spaces (SPEC §1, §5): matching an agent to its space, the order spaces are shown in, and the edits to
 * the `whistl` document. No I/O, no clock, no Android.
 */

/**
 * Removes a trailing `/` from a folder path before comparing, so `/home/u/web/` and `/home/u/web` are the same folder.
 * A lone `/` stays `/`. This function does not expand `~`: [FolderResolver] does, before a path is compared here.
 *
 * @param path the folder path as stored or as the core reports it.
 * @return the path with any trailing slash removed.
 */
fun normalizeFolder(path: String): String = if (path.length > 1) path.trimEnd('/').ifEmpty { "/" } else path

/**
 * The order spaces are shown in (SPEC §1): pinned spaces first, then by `order`. Spaces that tie keep their document
 * order, because the sort is stable. No other ordering is applied.
 *
 * @param spaces the spaces in document order.
 * @return the same spaces, sorted for display.
 */
fun sortSpaces(spaces: List<SpaceRecord>): List<SpaceRecord> =
    spaces.sortedWith(compareBy<SpaceRecord>({ !it.pinned }, { it.order }))

/**
 * The space an agent belongs to (SPEC §1, precedence in this order, 0.7.3):
 * 1. a space label — `whistl.space` from this app, `herdr.space` from the Herdr desktop app — that names a space on this
 *    machine. The label does not depend on any folder resolution;
 * 2. otherwise the tab label `herdr.tab`, mapped through [tabSpaceId] to the space that owns that tab. A desktop terminal
 *    whose `herdr.space` is unknown here still resolves when its tab does;
 * 3. otherwise the space whose resolved path is the terminal's `cwd`, after [normalizeFolder] on both; the deepest folder
 *    wins when one space is inside another, so a terminal started in `web/app` lands in `web/app` and not in `web`;
 * 4. otherwise `null`, shown as "No space".
 *
 * **The id and the tab are what the desktop and this app agree on.** A terminal started on the desktop carries the
 * desktop's own space id, which this app's document may not know yet; the shots at the id, then the tab, let it land in the
 * adopted space before the folder has to decide. A space whose [resolvedPath] is `null` (not resolved yet, or unresolvable)
 * never matches by cwd. A blank folder is treated the same way: it is not `/`, and it must not claim every terminal.
 *
 * @param terminal the agent's terminal.
 * @param spaces the machine's spaces, in display order.
 * @param resolvedPath the absolute path each space's folder resolved to, or `null` when it did not. The default compares
 *   the folder as stored, which is the rule for a folder that needs no resolution.
 * @param tabSpaceId the space that owns a tab, for a `herdr.tab` label. The default knows no tabs.
 * @return the matched space, or `null`.
 */
fun matchSpace(
    terminal: Terminal,
    spaces: List<SpaceRecord>,
    resolvedPath: (SpaceRecord) -> String? = { it.folder },
    tabSpaceId: (String) -> String? = { null },
): SpaceRecord? {
    val label = terminal.labels[Agent.SPACE_LABEL] ?: terminal.labels[Agent.HERDR_SPACE_LABEL]
    if (label != null) {
        spaces.firstOrNull { it.id == label }?.let { return it }
    }
    val tab = terminal.labels[Agent.HERDR_TAB_LABEL]
    if (tab != null) {
        tabSpaceId(tab)?.let { spaceId -> spaces.firstOrNull { it.id == spaceId } }?.let { return it }
    }
    val cwd = terminal.cwd?.takeIf { it.isNotBlank() }?.let(::normalizeFolder) ?: return null
    // A blank folder is not a folder: normalizing it to "" would make it a prefix of every absolute cwd (rpi5 spaces). It
    // still matches by label or tab above; only the path rules skip it.
    fun folderOf(space: SpaceRecord): String? =
        resolvedPath(space)?.takeIf { it.isNotBlank() }?.let(::normalizeFolder)
    // Deepest match wins: a folder inside another space is the more specific answer.
    return spaces.firstOrNull { space -> folderOf(space) == cwd }
        ?: spaces
            .mapNotNull { space -> folderOf(space)?.let { it to space } }
            .filter { (folder, _) -> cwd.startsWith(folder.trimEnd('/') + "/") }
            .maxByOrNull { (folder, _) -> folder.length }
            ?.second
}

/**
 * The doc space a terminal belongs to, including sub-agents (0.7.7).
 *
 * Direct matching is [matchSpace] first. When it yields no space, a terminal with a [Terminal.parent] walks its parent chain
 * on the same machine (via [terminalsByAddress]) and inherits the first ancestor that resolves to a doc space. A missing
 * parent entry, a cycle, or a chain that never matches yields `null`.
 *
 * @param terminal the terminal to resolve.
 * @param spaces the machine's spaces, in display order.
 * @param terminalsByAddress the machine's terminals, keyed by address, for parent lookup.
 * @param resolvedPath the absolute path each space's folder resolved to, or `null` when it did not.
 * @param tabSpaceId the space that owns a tab, for a `herdr.tab` label.
 * @return the matched space, or `null`.
 */
fun resolveTerminalSpace(
    terminal: Terminal,
    spaces: List<SpaceRecord>,
    terminalsByAddress: Map<String, Terminal> = emptyMap(),
    resolvedPath: (SpaceRecord) -> String? = { it.folder },
    tabSpaceId: (String) -> String? = { null },
): SpaceRecord? {
    var current: Terminal? = terminal
    val seen = HashSet<String>()
    while (current != null) {
        matchSpace(current, spaces, resolvedPath, tabSpaceId)?.let { return it }
        if (!seen.add(current.address)) return null
        current = current.parent?.let { parent -> terminalsByAddress[parent] }
    }
    return null
}

/**
 * The deepest non-blank `cwd` of a live terminal belonging to [spaceId] on [machineId], breaking depth ties by
 * terminal address ascending for stability. Returns `null` when the space has no live terminal with a usable `cwd`.
 *
 * @param agents the known agents across machines.
 * @param machineId the machine id.
 * @param spaceId the space id.
 * @return the normalized `cwd`, or `null`.
 */
fun liveSpaceFolder(agents: List<MachineAgent>, machineId: String, spaceId: String): String? =
    agents
        .asSequence()
        .filter { it.machineId == machineId && it.spaceId == spaceId }
        .map { it.agent.terminal }
        .filter { it.state == TerminalState.Live }
        .mapNotNull { terminal ->
            val cwd = terminal.cwd?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            terminal.address to normalizeFolder(cwd)
        }
        .sortedWith(compareByDescending<Pair<String, String>> { folderDepth(it.second) }.thenBy { it.first })
        .firstOrNull()
        ?.second

/** Path depth as segment count (`/` is 0, `/a` is 1, `/a/b` is 2). */
private fun folderDepth(path: String): Int =
    if (path == "/") 0 else path.count { it == '/' }

/**
 * Whether a space can launch a new agent right now, and which folder it will use (SPEC §2.3).
 *
 * Single source of truth shared by [AgentsRepository.start], `AgentsViewModel`, and `SpaceDetailViewModel`.
 */
sealed interface SpaceLaunchFolder {
    /**
     * The space can launch an agent in [path].
     *
     * @property path the folder path to launch in.
     * @property verified whether [path] is already verified on the current connection; when `false` (a live terminal's
     *   `cwd` that differs from the space's resolved effective folder), `start()` must probe it before `terminal.run`.
     */
    data class Ready(val path: String, val verified: Boolean) : SpaceLaunchFolder

    /** The machine is offline; takes precedence over every folder rule. */
    data object MachineOffline : SpaceLaunchFolder

    /** The space has no effective folder (blank) and no live terminal with a usable `cwd`. */
    data object NoFolder : SpaceLaunchFolder

    /** The space's effective folder has not been checked on this device yet (and no live terminal fallback applies). */
    data object NotChecked : SpaceLaunchFolder

    /**
     * The space's effective folder failed resolution on this connection (and no live terminal fallback applies).
     *
     * @property reason why the check failed.
     */
    data class Unavailable(val reason: UnresolvableReason) : SpaceLaunchFolder
}

/**
 * Resolves whether [space] on [group] can launch a new agent and which folder it should use (SPEC §2.3).
 *
 * Precedence:
 * 1. Offline machine → [SpaceLaunchFolder.MachineOffline] (offline beats every folder state);
 * 2. Pinned space with a locked folder (`folderLocked`, the desktop's `spaces-plus.locked_folder` held as the effective
 *    [SpaceRecord.folder]) → uses only that folder's resolution (never falls back to a live terminal elsewhere);
 * 3. Otherwise a live terminal in the space with a usable `cwd` (via [liveSpaceFolder]) → [SpaceLaunchFolder.Ready] with
 *    that `cwd`, marked `verified = true` only when it matches the space's already-resolved effective folder;
 * 4. Effective folder resolution → [SpaceLaunchFolder.Ready] when resolved, else [SpaceLaunchFolder.NoFolder],
 *    [SpaceLaunchFolder.NotChecked], or [SpaceLaunchFolder.Unavailable].
 *
 * @param group the machine's spaces and current connection/resolution state, or `null` when unavailable.
 * @param space the space to check.
 * @param agents the known agents (live or mixed; [liveSpaceFolder] filters to live terminals).
 * @return the launch folder decision.
 */
fun spaceLaunchFolder(
    group: MachineSpaces?,
    space: SpaceRecord,
    agents: List<MachineAgent>,
): SpaceLaunchFolder {
    if (group == null || group.offline) return SpaceLaunchFolder.MachineOffline
    val storedResolution = group.resolutionOf(space)
    val locked = space.pinned && space.folderLocked && space.folder.isNotBlank()
    if (!locked) {
        val liveFolder = liveSpaceFolder(agents, group.machineId, space.id)
        if (liveFolder != null) {
            val preResolved = (storedResolution as? FolderResolution.Resolved)
                ?.path
                ?.takeIf { normalizeFolder(it) == liveFolder }
            return if (preResolved != null) {
                SpaceLaunchFolder.Ready(path = preResolved, verified = true)
            } else {
                SpaceLaunchFolder.Ready(path = liveFolder, verified = false)
            }
        }
    }
    if (space.folder.isBlank()) return SpaceLaunchFolder.NoFolder
    return when (storedResolution) {
        is FolderResolution.Resolved -> SpaceLaunchFolder.Ready(path = storedResolution.path, verified = true)
        is FolderResolution.Unresolvable -> SpaceLaunchFolder.Unavailable(storedResolution.reason)
        null -> SpaceLaunchFolder.NotChecked
    }
}

/**
 * The name a new space gets when none is typed: the last segment of its folder, so `~/code/web-app` is `web-app`.
 *
 * @param folder the space's folder.
 * @return the last path segment, or the folder itself when there is none.
 */
fun defaultSpaceName(folder: String): String {
    val last = normalizeFolder(folder).substringAfterLast('/')
    return last.ifEmpty { folder }
}

/** Makes ids for new spaces (SPEC §5): `sp_` followed by 16 lowercase hex characters. */
fun interface SpaceIdSource {
    /**
     * A new id.
     *
     * @return the id, for example `sp_0123456789abcdef`.
     */
    fun next(): String
}

/**
 * Space ids from 8 random bytes. The byte source is injected: production passes a secure random, tests a seeded one.
 *
 * @param fill fills the array it is given with random bytes.
 * @return the id source.
 */
fun spaceIdsFrom(fill: (ByteArray) -> Unit): SpaceIdSource = SpaceIdSource {
    val bytes = ByteArray(8)
    fill(bytes)
    "sp_" + bytes.joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
}

/**
 * Adds a space at the end of the document.
 *
 * @param space the space to add.
 * @return the document with the space appended.
 */
fun SpacesDocument.withSpace(space: SpaceRecord): SpacesDocument = copy(spaces = spaces + space)

/**
 * The `order` for a space added at the end: one more than the highest existing order.
 *
 * @return the next order value.
 */
fun SpacesDocument.nextOrder(): Int = (spaces.maxOfOrNull { it.order } ?: -1) + 1

/**
 * Whether the document holds a space with this id.
 *
 * @param id the space id.
 * @return `true` when it does.
 */
fun SpacesDocument.hasSpace(id: String): Boolean = spaces.any { it.id == id }

/**
 * Applies [transform] to the space with [id]. Other spaces, and their unknown fields, are untouched.
 *
 * @param id the space id.
 * @param transform the change to the one space.
 * @return the document with that space changed; unchanged when no space has [id].
 */
fun SpacesDocument.mapSpace(id: String, transform: (SpaceRecord) -> SpaceRecord): SpacesDocument =
    copy(spaces = spaces.map { if (it.id == id) transform(it) else it })

/**
 * Removes the space with [id].
 *
 * @param id the space id.
 * @return the document without that space.
 */
fun SpacesDocument.without(id: String): SpacesDocument = copy(spaces = spaces.filterNot { it.id == id })

/**
 * Moves a space one place up or down within its own pinned group, by renumbering `order` to match the display
 * positions. A move across the pinned boundary, or past either end, leaves the document unchanged.
 *
 * @param id the space to move.
 * @param up `true` to move it earlier, `false` for later.
 * @return the document with the new order values.
 */
fun SpacesDocument.moved(id: String, up: Boolean): SpacesDocument {
    val sorted = sortSpaces(spaces).toMutableList()
    val index = sorted.indexOfFirst { it.id == id }
    if (index < 0) return this
    val other = if (up) index - 1 else index + 1
    if (other !in sorted.indices || sorted[other].pinned != sorted[index].pinned) return this
    val tmp = sorted[index]
    sorted[index] = sorted[other]
    sorted[other] = tmp
    val position = sorted.mapIndexed { i, record -> record.id to i }.toMap()
    return copy(spaces = spaces.map { it.copy(order = position.getValue(it.id)) })
}
