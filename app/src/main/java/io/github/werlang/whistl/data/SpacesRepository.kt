package io.github.werlang.whistl.data

import io.github.werlang.whistl.core.rpc.Conflict
import io.github.werlang.whistl.core.rpc.DocValue
import io.github.werlang.whistl.core.rpc.HcClient
import io.github.werlang.whistl.core.rpc.HcException
import io.github.werlang.whistl.core.rpc.NotFound
import io.github.werlang.whistl.core.rpc.TransportLost
import io.github.werlang.whistl.domain.Rejection
import io.github.werlang.whistl.domain.Terminal
import io.github.werlang.whistl.domain.TerminalState
import io.github.werlang.whistl.domain.Validation
import io.github.werlang.whistl.domain.validateFolder
import io.github.werlang.whistl.domain.validateSpaceName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import java.util.concurrent.ConcurrentHashMap

/** The legacy document earlier Whistl versions kept spaces in (SPEC §5). It is migrated once into [HERDR_DOCUMENT]. */
const val WHISTL_DOCUMENT: String = "whistl"

/** Unknown top-level key in the legacy [WHISTL_DOCUMENT] marking its one-time migration as done. */
const val MIGRATED_TO_HERDR_APP: String = "migratedToHerdrApp"

/** The folder a new space gets when none is typed (SPEC §1). */
const val DEFAULT_FOLDER: String = "~"

/** Write attempts for one space change before a conflict is reported (see [herdrDocReadModifyWrite]). */
private const val MAX_ATTEMPTS: Int = 5

/** Give a transient folder probe failure one more chance after the other spaces have been checked. */
private const val FOLDER_RETRY_DELAY_MS: Long = 500

private val transientFolderErrors = setOf(
    UnresolvableReason.Timeout, UnresolvableReason.BadOutput, UnresolvableReason.HomeUnreadable,
)

/**
 * One machine's spaces, in display order (SPEC §1: pinned first, then order).
 *
 * @property machineId the machine.
 * @property offline `true` when the machine is not connected: the spaces come from the cache.
 * @property spaces the spaces, sorted for display.
 * @property resolutions each space's folder resolution, keyed by space id (phase 4 decision 1). A space with no entry has
 *   not been resolved on this device yet: its machine has never connected with that folder. An [FolderResolution.Unresolvable]
 *   entry is the typed error the space row shows.
 * @property tabSpaces the space each Herdr desktop tab belongs to, keyed by tab id (0.7.3). Agents whose `herdr.tab` label
 *   names one of these resolve to the owning space. Empty until the desktop's document has been read.
 * @property tabNames the desktop's own tab names, keyed by tab id. A terminal that resolves to a tab gets the tab's
 *   non-blank name here first; the map is per machine, like [tabSpaces].
 * @property desktopSpaceNames the raw `name` the desktop's document gives each space id. It is the context for a `where`
 *   prefix after the user renaming the Whistl space, because the Herdr text keeps the desktop name.
 * @property terminalTabs the desktop tab that holds each terminal pane, keyed by terminal address. A terminal's exact
 *   pane block in the tab's `root` resolves it here before any `herdr.tab` label is considered.
 */
data class MachineSpaces(
    val machineId: String,
    val offline: Boolean,
    val spaces: List<SpaceRecord>,
    val resolutions: Map<String, FolderResolution> = emptyMap(),
    val tabSpaces: Map<String, String> = emptyMap(),
    val tabNames: Map<String, String> = emptyMap(),
    val desktopSpaceNames: Map<String, String> = emptyMap(),
    val terminalTabs: Map<String, String> = emptyMap(),
) {
    /**
     * The resolution of a space's folder.
     *
     * @param space a space of this machine.
     * @return the resolution, or `null` when the folder has not been resolved yet.
     */
    fun resolutionOf(space: SpaceRecord): FolderResolution? = resolutions[space.id]

    /**
     * The absolute path a space's folder resolved to. Agents are matched by cwd against this path.
     *
     * @param space a space of this machine.
     * @return the resolved path, or `null` when it is unknown or unresolvable.
     */
    fun resolvedPathOf(space: SpaceRecord): String? = (resolutionOf(space) as? FolderResolution.Resolved)?.path
}

/** Which field of a space edit was rejected. */
enum class SpaceField {
    /** The folder path. */
    Folder,

    /** The space name. */
    Name,
}

/** The outcome of a space edit. Invalid input and missing targets are values, not exceptions. */
sealed interface SpaceResult {
    /**
     * The edit was written.
     *
     * @property spaceId the space the edit concerns (the new id, for a create).
     */
    data class Done(val spaceId: String) : SpaceResult

    /**
     * The input was rejected. Nothing was written.
     *
     * @property field the field that failed.
     * @property reason why.
     */
    data class Rejected(val field: SpaceField, val reason: Rejection) : SpaceResult

    /**
     * No space with that id is in the machine's document.
     *
     * @property spaceId the id that was looked for.
     */
    data class UnknownSpace(val spaceId: String) : SpaceResult

    /** The machine is not connected, so nothing can be written. */
    data object MachineOffline : SpaceResult
}

/** What came of renaming an agent's desktop tab ([SpacesRepository.renameAgentTab]). */
sealed interface TabRename {
    /**
     * The desktop tab's `name` was written.
     *
     * @property tabId the tab whose name changed.
     */
    data class Renamed(val tabId: String) : TabRename

    /** The terminal is in no desktop tab (or the desktop has no document): nothing was written. */
    data object NoTab : TabRename

    /** The machine is not connected, or the connection dropped during the write. */
    data object Offline : TabRename
}

/**
 * The spaces on each machine, and the edits to them (SPEC §1, §5).
 *
 * The desktop's [HERDR_DOCUMENT] is the single source of truth. Every write goes through a compare-and-set loop on it that
 * keeps every space object raw, so `tabs`, per-tab `root` and unknown fields survive; a concurrent writer's change survives
 * too. The legacy [WHISTL_DOCUMENT] is imported into it once per machine and never read as authority again.
 */
interface SpacesRepository {
    /**
     * Spaces per machine, in machine order.
     *
     * @return a state flow of the groups.
     */
    fun groups(): StateFlow<List<MachineSpaces>>

    /**
     * Creates a space. The id is new; the folder defaults to `~`; a blank name defaults to the folder's last segment.
     *
     * @param machineId the machine.
     * @param folder the folder on the machine.
     * @param name the display name, or blank for the default.
     * @return the new space's id, or the rejected field.
     */
    suspend fun create(machineId: String, folder: String = DEFAULT_FOLDER, name: String = ""): SpaceResult

    /**
     * Renames a space.
     *
     * @param machineId the machine.
     * @param spaceId the space.
     * @param name the new name.
     * @return the result of the edit.
     */
    suspend fun rename(machineId: String, spaceId: String, name: String): SpaceResult

    /**
     * Pins or unpins a space by writing `spaces-plus.pinned` in its object in [HERDR_DOCUMENT].
     *
     * @param machineId the machine.
     * @param spaceId the space.
     * @param pinned the new pin state.
     * @return the result of the edit.
     */
    suspend fun setPinned(machineId: String, spaceId: String, pinned: Boolean): SpaceResult

    /**
     * Moves a space one place up within its pinned group by reordering [HERDR_DOCUMENT]'s `spaces` array. At the top of the
     * group nothing changes.
     *
     * @param machineId the machine.
     * @param spaceId the space.
     * @return the result of the edit.
     */
    suspend fun moveUp(machineId: String, spaceId: String): SpaceResult

    /**
     * Moves a space one place down within its pinned group by reordering [HERDR_DOCUMENT]'s `spaces` array. At the bottom of
     * the group nothing changes.
     *
     * @param machineId the machine.
     * @param spaceId the space.
     * @return the result of the edit.
     */
    suspend fun moveDown(machineId: String, spaceId: String): SpaceResult

    /**
     * Renames the Herdr desktop tab that holds [terminal] in [HERDR_DOCUMENT], replacing only that tab's `name`.
     *
     * Resolves the terminal's tab with [agentTabId] (the pane block's address in a tab `root`, else a top-level
     * terminal's `herdr.tab` label when the tab exists). The first read checks that the document and tab exist, so no
     * write is attempted when there is no tab. The compare-and-set write re-resolves the tab on every attempt and leaves
     * the document unchanged when the tab vanished meanwhile, reporting [TabRename.NoTab]. A document read error other
     * than a lost connection is [TabRename.NoTab]; a [Conflict] after the allowed attempts propagates.
     *
     * @param machineId the machine.
     * @param terminal the terminal whose tab is renamed.
     * @param name the new tab name.
     * @return what happened.
     */
    suspend fun renameAgentTab(machineId: String, terminal: Terminal, name: String): TabRename

    /**
     * Closes a space: kills the live agents that match it, then removes it from [HERDR_DOCUMENT]. Because that document is
     * the single source of truth, the space is gone for good and does not come back on a later refresh.
     *
     * @param machineId the machine.
     * @param spaceId the space.
     * @return the result of the edit.
     */
    suspend fun close(machineId: String, spaceId: String): SpaceResult
}

/**
 * The default [SpacesRepository] (round p3r2).
 *
 * [HERDR_DOCUMENT] of each machine is read when the machine connects, and again when the events channel reports a `doc`
 * change for it. The last copy is kept in [SpacesCache], so an offline machine still shows its spaces, flagged offline.
 * Writes run through [herdrDocReadModifyWrite] with the machine's live client. On the first refresh the legacy
 * [WHISTL_DOCUMENT] spaces missing from [HERDR_DOCUMENT] are imported by id and the legacy document is marked
 * [MIGRATED_TO_HERDR_APP] so a later close can never re-import them.
 *
 * On each connection the folders of the spaces are resolved (see [FolderResolver]) in a job of their own, so a slow probe
 * never holds up the connection state. Only the current connection's verdict can enable starting an agent.
 * Previously resolved paths in [folderCache] are used for offline display and never written to the document.
 *
 * @param scope the scope for watchers and resolution jobs.
 * @param machines the machines and their leases.
 * @param cache the cache of the last document per machine.
 * @param folderCache the cache of resolved folder paths per machine, kept on this device only.
 * @param documentChanges where `doc` changes arrive.
 * @param ids the source of new space ids.
 */
class DefaultSpacesRepository(
    private val scope: CoroutineScope,
    private val machines: MachinesRepository,
    private val cache: SpacesCache,
    private val folderCache: ResolvedFolderCache,
    private val documentChanges: DocumentChanges,
    private val ids: SpaceIdSource,
) : SpacesRepository {
    private val documents = ConcurrentHashMap<String, SpacesDocument>()
    private val online = ConcurrentHashMap<String, Boolean>()
    private val leases = ConcurrentHashMap<String, MachineLease>()
    private val watchers = ConcurrentHashMap<String, Job>()
    private val view = MutableStateFlow<List<MachineSpaces>>(emptyList())

    /** The latest verdict per machine and folder, from the connection that produced it. */
    private val verdicts = ConcurrentHashMap<String, ConcurrentHashMap<String, FolderResolution>>()

    /** The folder resolver of each live connection, by machine. Removed when the machine goes offline. */
    private val resolvers = ConcurrentHashMap<String, FolderResolver>()

    /** The resolution job of each machine, cancelled when its connection ends or a newer one replaces it. */
    private val resolving = ConcurrentHashMap<String, Job>()

    /**
     * The desktop's tabs and spaces per machine, from one successful read of [HERDR_DOCUMENT]. Publishing both maps from this
     * one snapshot keeps an owner and a name from the same revision.
     */
    private val desktopReads = ConcurrentHashMap<String, DesktopRead>()

    /** One refresh at a time per machine: a connection refresh and a doc-triggered one must not overwrite each other. */
    private val refreshLocks = ConcurrentHashMap<String, Mutex>()

    /**
     * Machines whose legacy [WHISTL_DOCUMENT] migration ran in this process. The persisted marker in the legacy document
     * is the cross-restart source of truth; this guard also keeps an old Whistl client that drops unknown fields from
     * becoming authoritative again during the same session.
     */
    private val migratedMachines = ConcurrentHashMap.newKeySet<String>()

    /**
     * One coherent desktop read: the tabs by id, the spaces by id (the first entry of a duplicate id), and the tab of
     * each terminal pane block.
     */
    private data class DesktopRead(
        val tabs: Map<String, DesktopTab>,
        val spaces: Map<String, DesktopSpace>,
        val terminalTabs: Map<String, String>,
    )

    override fun groups(): StateFlow<List<MachineSpaces>> = view.asStateFlow()

    init {
        scope.launch {
            machines.machines().collect { list -> reconcile(list.map { it.id }.toSet()) }
        }
        scope.launch {
            documentChanges.changes.collect { id -> if (online[id] == true) refresh(id) }
        }
    }

    override suspend fun create(machineId: String, folder: String, name: String): SpaceResult {
        val path = when (val r = validateFolder(folder.ifBlank { DEFAULT_FOLDER })) {
            is Validation.Valid -> r.value
            is Validation.Invalid -> return SpaceResult.Rejected(SpaceField.Folder, r.reason)
        }
        val spaceName = when (val r = validateSpaceName(name.ifBlank { defaultSpaceName(path) })) {
            is Validation.Valid -> r.value
            is Validation.Invalid -> return SpaceResult.Rejected(SpaceField.Name, r.reason)
        }
        val id = ids.next()
        val written = write(machineId) { doc -> doc.appendSpace(id, spaceName, path) }
        if (!written) return SpaceResult.MachineOffline
        // The new folder is resolved now, on this connection, not when the core's doc event comes back (phase 4 r2, F4).
        resolveFolders(machineId)
        return SpaceResult.Done(id)
    }

    override suspend fun rename(machineId: String, spaceId: String, name: String): SpaceResult {
        val spaceName = when (val r = validateSpaceName(name)) {
            is Validation.Valid -> r.value
            is Validation.Invalid -> return SpaceResult.Rejected(SpaceField.Name, r.reason)
        }
        // The desktop document is the single source of truth: a Whistl Rename updates its name directly, keeping every
        // other field of the space (tabs, root, unknown keys, spaces-plus) untouched.
        return change(machineId, spaceId) { doc ->
            doc.mapSpace(spaceId) { raw -> HerdrSpace(raw).withName(spaceName).raw }
        }
    }

    override suspend fun renameAgentTab(machineId: String, terminal: Terminal, name: String): TabRename {
        val client = leases[machineId]?.client() ?: return TabRename.Offline
        val check = try {
            client.docGet(HERDR_DOCUMENT)
        } catch (e: TransportLost) {
            return TabRename.Offline
        } catch (e: HcException) {
            return TabRename.NoTab
        }
        if (HerdrDocument.fromJson(check.value).spaces.isEmpty()) return TabRename.NoTab
        if (agentTabId(terminal, parseDesktopTerminalTabs(check.value), parseDesktopTabs(check.value).keys) == null) {
            return TabRename.NoTab
        }
        var resolvedTab: String? = null
        val written = write(machineId) { doc ->
            val value = doc.toJson()
            val tabId = agentTabId(terminal, parseDesktopTerminalTabs(value), parseDesktopTabs(value).keys)
            resolvedTab = tabId
            if (tabId == null) doc else doc.withTabName(tabId, name)
        }
        if (!written) return TabRename.Offline
        val tabId = resolvedTab ?: return TabRename.NoTab
        return TabRename.Renamed(tabId)
    }

    override suspend fun setPinned(machineId: String, spaceId: String, pinned: Boolean): SpaceResult =
        change(machineId, spaceId) { doc ->
            doc.mapSpace(spaceId) { raw -> HerdrSpace(raw).withPinned(pinned).raw }
        }

    override suspend fun moveUp(machineId: String, spaceId: String): SpaceResult =
        change(machineId, spaceId) { it.moved(spaceId, up = true) }

    override suspend fun moveDown(machineId: String, spaceId: String): SpaceResult =
        change(machineId, spaceId) { it.moved(spaceId, up = false) }

    override suspend fun close(machineId: String, spaceId: String): SpaceResult {
        if (documents[machineId]?.hasSpace(spaceId) == false) return SpaceResult.UnknownSpace(spaceId)
        val client = leases[machineId]?.client() ?: return SpaceResult.MachineOffline
        val known = documents[machineId]?.spaces.orEmpty()
        val knownTabs = desktopReads[machineId]?.tabs.orEmpty().mapValues { (_, tab) -> tab.spaceId }
        try {
            val terminals = client.terminalList().terminals
            val byAddress = terminals.associateBy { it.address }
            for (terminal in terminals) {
                val match = resolveTerminalSpace(
                    terminal,
                    known,
                    terminalsByAddress = byAddress,
                    resolvedPath = { resolutionOf(machineId, it.folder).resolvedPath() },
                    tabSpaceId = { tab -> knownTabs[tab] },
                )
                if (terminal.state == TerminalState.Live && match?.id == spaceId) {
                    try {
                        client.terminalKill(terminal.address)
                    } catch (e: NotFound) {
                        // Already gone: nothing to kill.
                    }
                }
            }
        } catch (e: TransportLost) {
            return SpaceResult.MachineOffline
        }
        return change(machineId, spaceId) { it.without(spaceId) }
    }

    /** Applies one edit to an existing space, after checking that the space is there. */
    private suspend fun change(machineId: String, spaceId: String, transform: (HerdrDocument) -> HerdrDocument): SpaceResult {
        if (documents[machineId]?.hasSpace(spaceId) == false) return SpaceResult.UnknownSpace(spaceId)
        return if (write(machineId, transform)) SpaceResult.Done(spaceId) else SpaceResult.MachineOffline
    }

    /**
     * Runs [change] through the compare-and-set loop on [HERDR_DOCUMENT] with the machine's live client. Returns `false` when
     * the machine is not connected or the connection drops during the write.
     */
    private suspend fun write(machineId: String, change: (HerdrDocument) -> HerdrDocument): Boolean {
        val client = leases[machineId]?.client() ?: return false
        val written = try {
            herdrDocReadModifyWrite(client, MAX_ATTEMPTS, change)
        } catch (e: TransportLost) {
            return false
        }
        rememberDesktopRead(machineId, written)
        remember(machineId, written.toSpacesDocument())
        return true
    }

    /** Starts a watcher for each new machine, and stops the watcher of each machine that was removed. */
    private suspend fun reconcile(current: Set<String>) {
        for (id in watchers.keys.toList()) {
            if (id !in current) {
                watchers.remove(id)?.cancelAndJoin()
                documents.remove(id)
                online.remove(id)
                verdicts.remove(id)
                cache.remove(id)
                folderCache.remove(id)
                desktopReads.remove(id)
                refreshLocks.remove(id)
                migratedMachines.remove(id)
            }
        }
        for (id in current) {
            if (!watchers.containsKey(id)) {
                documents.putIfAbsent(id, cache.get(id) ?: SpacesDocument.empty())
                watchers[id] = scope.launch { watch(id) }
            }
        }
        publish()
    }

    /** Follows one machine's connection: reads its document when it connects, and marks it offline otherwise. */
    private suspend fun watch(id: String) {
        val lease = try {
            machines.acquire(id)
        } catch (e: NoSuchElementException) {
            return
        }
        leases[id] = lease
        try {
            machines.observe(id).collect { state ->
                val connected = state is ConnectionState.Connected
                online[id] = connected
                if (connected) startConnection(id) else endConnection(id)
                publish()
                if (connected) refresh(id)
            }
        } catch (e: NoSuchElementException) {
            return
        } finally {
            withContext(NonCancellable) {
                endConnection(id)
                leases.remove(id)
                online.remove(id)
                lease.release()
                publish()
            }
        }
    }

    /** A connection has opened: give its resolver and verdicts a fresh scope. */
    private fun startConnection(id: String) {
        val client = leases[id]?.client() ?: return
        resolvers[id] = FolderResolver(id, client, folderCache)
        verdicts[id] = ConcurrentHashMap()
    }

    /** The connection has ended: discard its live verdicts and stop its probes. */
    private fun endConnection(id: String) {
        resolving.remove(id)?.cancel()
        resolvers.remove(id)
        verdicts.remove(id)
    }

    /**
     * Reads the desktop document from the live client, runs the one-time legacy migration if needed, and keeps it. A read
     * that fails keeps the copy already held. Refreshes of one machine are serialized: a connection refresh and a
     * doc-triggered refresh can arrive together, and the older desktop read must not win the compare-and-set of the newer one.
     */
    private suspend fun refresh(id: String) {
        refreshLocks.getOrPut(id) { Mutex() }.withLock { refreshLocked(id) }
    }

    /** The body of [refresh], already serialized per machine. */
    private suspend fun refreshLocked(id: String) {
        val client = leases[id]?.client() ?: return
        val read = try {
            client.docGet(HERDR_DOCUMENT)
        } catch (e: HcException) {
            return
        }
        val current = HerdrDocument.fromJson(read.value)
        val herdr = migrateLegacyWhistl(id, client, current)
        rememberDesktopRead(id, herdr)
        remember(id, herdr.toSpacesDocument())
        resolveFolders(id)
    }

    /** Stores the tab, space and terminal-pane maps of one coherent desktop document snapshot. */
    private fun rememberDesktopRead(machineId: String, document: HerdrDocument) {
        val value = document.toJson()
        desktopReads[machineId] = DesktopRead(
            tabs = parseDesktopTabs(value),
            spaces = indexDesktopSpaces(parseDesktopSpaces(value)),
            terminalTabs = parseDesktopTerminalTabs(value),
        )
    }

    /**
     * Imports spaces from the legacy [WHISTL_DOCUMENT] into [HERDR_DOCUMENT] once.
     *
     * Runs only when the legacy document is an object without `"migratedToHerdrApp": true` and has a non-empty `spaces`
     * array. Every legacy space whose id is not already in [current] (or the latest document on a CAS conflict) is appended
     * with its id kept verbatim (`sp_...` included), its name and folder, `tabs: []`, and `"spaces-plus": {"pinned": true}`
     * only when it was pinned. Duplicate folders are preserved; identity is always the id. Once the import succeeds, or
     * when there was nothing missing, the legacy document is marked migrated via compare-and-set, keeping its old spaces and
     * unknown fields untouched so an old Whistl client does not break and a later close in `herdr-app` can never re-import
     * from stale legacy data.
     *
     * @param machineId the machine.
     * @param client the machine's live client.
     * @param current the document just read from [HERDR_DOCUMENT].
     * @return [current] or the document after migration.
     */
    private suspend fun migrateLegacyWhistl(
        machineId: String,
        client: HcClient,
        current: HerdrDocument,
    ): HerdrDocument {
        if (machineId in migratedMachines) return current
        val legacyRead = try {
            client.docGet(WHISTL_DOCUMENT)
        } catch (e: HcException) {
            return current
        }
        val legacyRoot = legacyRead.value as? JsonObject ?: return current
        if ((legacyRoot[MIGRATED_TO_HERDR_APP] as? JsonPrimitive)?.booleanOrNull == true) {
            migratedMachines.add(machineId)
            return current
        }
        val legacy = try {
            SpacesDocument.fromJson(legacyRead.value)
        } catch (e: DocumentException) {
            return current
        }
        if (legacy.spaces.isEmpty()) return current
        val orderedLegacy = sortSpaces(legacy.spaces)
        val knownIds = current.spaces.mapNotNull { HerdrSpace(it).id }.toSet()
        val migrated = if (orderedLegacy.none { it.id !in knownIds }) {
            current
        } else {
            try {
                herdrDocReadModifyWrite(client, MAX_ATTEMPTS) { doc ->
                    val ids = doc.spaces.mapNotNull { HerdrSpace(it).id }.toMutableSet()
                    val toAdd = orderedLegacy.filter { ids.add(it.id) }
                    if (toAdd.isEmpty()) {
                        doc
                    } else {
                        doc.copy(spaces = doc.spaces + toAdd.map(::legacySpaceToJson))
                    }
                }
            } catch (e: Conflict) {
                return current
            } catch (e: HcException) {
                return current
            }
        }
        markLegacyMigrated(client, legacyRead)
        migratedMachines.add(machineId)
        return migrated
    }

    /** The `herdr-app` object for a space imported from [WHISTL_DOCUMENT]. */
    private fun legacySpaceToJson(space: SpaceRecord): JsonObject {
        val fields = LinkedHashMap<String, JsonElement>()
        fields["id"] = JsonPrimitive(space.id)
        fields["name"] = JsonPrimitive(space.name)
        fields["folder"] = JsonPrimitive(space.folder)
        fields["tabs"] = JsonArray(emptyList())
        if (space.pinned) {
            fields[SPACES_PLUS_KEY] = JsonObject(mapOf(SPACES_PLUS_PINNED_KEY to JsonPrimitive(true)))
        }
        return JsonObject(fields)
    }

    /**
     * Writes `"migratedToHerdrApp": true` into [WHISTL_DOCUMENT] via compare-and-set, keeping every field already there.
     * A conflict re-reads and retries up to [MAX_ATTEMPTS]; failure is not fatal because the next refresh re-checks.
     */
    private suspend fun markLegacyMigrated(client: HcClient, firstRead: DocValue) {
        var conflicts = 0
        var pendingRead: DocValue? = firstRead
        while (true) {
            val read = pendingRead ?: try {
                client.docGet(WHISTL_DOCUMENT)
            } catch (e: HcException) {
                return
            }
            pendingRead = null
            val root = read.value as? JsonObject ?: return
            if ((root[MIGRATED_TO_HERDR_APP] as? JsonPrimitive)?.booleanOrNull == true) return
            val updated = JsonObject(root + (MIGRATED_TO_HERDR_APP to JsonPrimitive(true)))
            try {
                client.docSet(WHISTL_DOCUMENT, updated, read.version)
                return
            } catch (e: Conflict) {
                conflicts++
                if (conflicts >= MAX_ATTEMPTS) return
            } catch (e: HcException) {
                return
            }
        }
    }

    /**
     * Resolves the folders of the machine's spaces on its live connection, in a job of its own, so a slow probe never holds
     * up the connection state. A newer call replaces the job still running. Retry transient failures once after the first
     * pass so one slow folder does not delay the other folders or keep New agent disabled for the entire connection.
     *
     * @param id the machine.
     */
    private fun resolveFolders(id: String) {
        val resolver = resolvers[id] ?: return
        val connectionVerdicts = verdicts[id] ?: return
        resolving.remove(id)?.cancel()
        resolving[id] = scope.launch {
            // A blank folder is not probed: there is no path to check, and the space stays usable by label and tab.
            val folders = documents[id]?.spaces.orEmpty().map { it.folder }.filter { it.isNotBlank() }.distinct()
            try {
                val retry = folders.filter { folder ->
                    val verdict = resolveFolder(folder, resolver, connectionVerdicts)
                    verdict is FolderResolution.Unresolvable && verdict.reason in transientFolderErrors
                }
                if (retry.isNotEmpty()) {
                    delay(FOLDER_RETRY_DELAY_MS)
                    retry.forEach { resolveFolder(it, resolver, connectionVerdicts) }
                }
            } catch (_: TransportLost) {
                // The next connection will check the folders again.
            }
        }
    }

    /** Publishes a probe's verdict into the current job's connection snapshot. */
    private suspend fun resolveFolder(
        folder: String,
        resolver: FolderResolver,
        connectionVerdicts: MutableMap<String, FolderResolution>,
    ): FolderResolution {
        val verdict = resolver.resolve(folder)
        currentCoroutineContext().ensureActive()
        connectionVerdicts[folder] = verdict
        publish()
        return verdict
    }

    /**
     * The current connection's verdict, or the last saved resolved path when offline.
     *
     * @param machineId the machine.
     * @param folder the folder as typed.
     * @return the resolution, or `null` when none is known.
     */
    private fun resolutionOf(machineId: String, folder: String): FolderResolution? =
        if (online[machineId] == true) verdicts[machineId]?.get(folder)
        else folderCache.get(machineId, folder)?.let { FolderResolution.Resolved(it) }

    private fun remember(id: String, doc: SpacesDocument) {
        documents[id] = doc
        cache.put(id, doc)
        publish()
    }

    private fun publish() {
        view.value = machines.machines().value.map { machine ->
            val spaces = sortSpaces(documents[machine.id]?.spaces.orEmpty())
            val desktop = desktopReads[machine.id]
            val tabs = desktop?.tabs.orEmpty()
            MachineSpaces(
                machineId = machine.id,
                offline = online[machine.id] != true,
                spaces = spaces,
                resolutions = spaces.filter { it.folder.isNotBlank() }.mapNotNull { space ->
                    resolutionOf(machine.id, space.folder)?.let { space.id to it }
                }.toMap(),
                tabSpaces = tabs.mapValues { (_, tab) -> tab.spaceId },
                tabNames = tabs.mapNotNull { (id, tab) -> tab.name?.let { id to it } }.toMap(),
                desktopSpaceNames = desktop?.spaces.orEmpty().mapValues { (_, space) -> space.name },
                terminalTabs = desktop?.terminalTabs.orEmpty(),
            )
        }
    }
}

/**
 * The resolved path inside a resolution, or `null` for no resolution or an unresolvable folder.
 *
 * @return the path, or `null`.
 */
private fun FolderResolution?.resolvedPath(): String? = (this as? FolderResolution.Resolved)?.path
