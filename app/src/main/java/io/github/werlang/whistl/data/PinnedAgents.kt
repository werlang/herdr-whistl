package io.github.werlang.whistl.data

import io.github.werlang.whistl.domain.TerminalState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Where the pinned agents are kept: a small set of keys, on this device only (phase 9, SPEC §2.4).
 */
interface PinnedAgentsStore {
    /** @return the keys that were saved. */
    fun read(): Set<String>

    /** @param keys the keys to save. */
    fun write(keys: Set<String>)
}

/**
 * The agents the user pinned. In the app the truth is the core's shared `herdr.pinned` terminal label; this interface keeps
 * the screens' reactive view of the pinned keys and lets tests use an in-memory [DefaultPinnedAgents] or fake.
 */
interface PinnedAgents {
    /** The pinned agent keys, as [key] builds them. */
    val pinned: StateFlow<Set<String>>

    /**
     * Pins an unpinned agent, or unpins a pinned one.
     *
     * @param key the agent's key.
     */
    fun toggle(key: String)

    companion object {
        /**
         * @param machineId the machine the agent runs on.
         * @param address the terminal address.
         * @return the key the store holds.
         */
        fun key(machineId: String, address: String): String = "$machineId/$address"
    }
}

/**
 * [PinnedAgents] over a local store, kept for tests and as the legacy migration source.
 *
 * @param store where the keys are kept.
 */
class DefaultPinnedAgents(private val store: PinnedAgentsStore) : PinnedAgents {
    private val state = MutableStateFlow(store.read())

    override val pinned: StateFlow<Set<String>> = state.asStateFlow()

    override fun toggle(key: String) {
        val next = if (key in state.value) state.value - key else state.value + key
        state.value = next
        store.write(next)
    }
}

/**
 * [PinnedAgents] backed by the core's shared `herdr.pinned` terminal label.
 *
 * The pinned set is derived reactively from [agents]: an agent is pinned when its terminal carries a non-empty
 * `herdr.pinned` label. [toggle] parses the `machineId/address` key and sends [AgentAction.SetPinned] with the opposite
 * state. A legacy local [legacyStore] is migrated once: while it has keys, each matching live terminal that appears gets
 * `herdr.pinned="1"` through the core and its key is removed from the store, retiring the local preference.
 *
 * @param scope the scope for the reactive state and core actions.
 * @param agents the agents repository, the source of live terminals and where actions are sent.
 * @param legacyStore the old device-only pinned store, migrated once when matching live terminals appear.
 */
class CorePinnedAgents(
    private val scope: CoroutineScope,
    private val agents: AgentsRepository,
    private val legacyStore: PinnedAgentsStore,
) : PinnedAgents {
    override val pinned: StateFlow<Set<String>> = agents.agents
        .map { list -> pinnedKeys(list) }
        .stateIn(scope, SharingStarted.Eagerly, pinnedKeys(agents.agents.value))

    /** Legacy keys not migrated yet. Empty once every key found a live terminal and was applied. */
    private val legacyKeys = ConcurrentHashMap.newKeySet<String>().apply { addAll(legacyStore.read()) }

    /** Keys whose migration action is currently in flight, so one emission cannot launch it twice. */
    private val migrating = ConcurrentHashMap.newKeySet<String>()

    init {
        if (legacyKeys.isNotEmpty()) {
            scope.launch {
                agents.agents.collect { list ->
                    for (item in list) {
                        val terminal = item.agent.terminal
                        if (terminal.state != TerminalState.Live) continue
                        val key = PinnedAgents.key(item.machineId, terminal.address)
                        if (key !in legacyKeys || !migrating.add(key)) continue
                        if (item.agent.isPinned) {
                            clearLegacy(key)
                            continue
                        }
                        scope.launch {
                            val outcome = agents.act(item.machineId, terminal.address, AgentAction.SetPinned(true))
                            if (outcome == ActionResult.Done || outcome == ActionResult.Gone) clearLegacy(key)
                            migrating.remove(key)
                        }
                    }
                }
            }
        }
    }

    override fun toggle(key: String) {
        val slash = key.indexOf('/')
        if (slash <= 0 || slash >= key.lastIndex) return
        val machineId = key.substring(0, slash)
        val address = key.substring(slash + 1)
        val currentlyPinned = key in pinned.value
        scope.launch {
            agents.act(machineId, address, AgentAction.SetPinned(!currentlyPinned))
        }
    }

    /** Removes one migrated key from the legacy store and leaves an in-flight marker cleared. */
    private fun clearLegacy(key: String) {
        synchronized(legacyKeys) {
            legacyKeys.remove(key)
            migrating.remove(key)
            legacyStore.write(legacyKeys.toSet())
        }
    }

    /** The pinned keys carried by the terminals' shared `herdr.pinned` labels. */
    private fun pinnedKeys(list: List<MachineAgent>): Set<String> = list.asSequence()
        .filter { it.agent.isPinned }
        .map { PinnedAgents.key(it.machineId, it.agent.terminal.address) }
        .toSet()
}
