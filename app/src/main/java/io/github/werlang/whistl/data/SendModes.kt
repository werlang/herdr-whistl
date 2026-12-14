package io.github.werlang.whistl.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * How the Agent screen dispatches messages while the agent is working (SPEC §2.5).
 *
 * Matches the Herdr desktop mod's `loadSendMode` / `toggleSendMode`: each terminal defaults to [Steer] and remembers
 * its own toggle on this device.
 *
 * @property wire the stable string stored in preferences.
 */
enum class SendMode(val wire: String) {
    /** Send immediately via `terminal.send` even while the agent is working. */
    Steer("steer"),

    /** Hold messages in a FIFO queue while the agent is working and send them once it becomes idle or done. */
    Queue("queue");

    companion object {
        /**
         * Decodes a persisted [wire] value, returning `null` for missing or unrecognised values so callers fall back
         * cleanly to [Steer].
         *
         * @param value the stored wire string.
         * @return the matching [SendMode], or `null`.
         */
        fun fromWire(value: String?): SendMode? = entries.firstOrNull { it.wire == value }
    }
}

/**
 * Persistence seam for per-terminal [SendMode] preferences on this device (SPEC §2.5).
 */
interface SendModesStore {
    /** @return the saved modes keyed by [SendModes.key]. */
    fun read(): Map<String, SendMode>

    /**
     * Persists [mode] for [key].
     *
     * @param key the terminal key from [SendModes.key].
     * @param mode the mode to persist.
     */
    fun write(key: String, mode: SendMode)
}

/**
 * In-memory [SendModesStore], used as the default in tests and previews where no Android preferences exist.
 *
 * @param initial initial per-terminal modes.
 */
class InMemorySendModesStore(initial: Map<String, SendMode> = emptyMap()) : SendModesStore {
    private val map = initial.toMutableMap()

    override fun read(): Map<String, SendMode> = map.toMap()

    override fun write(key: String, mode: SendMode) {
        map[key] = mode
    }
}

/**
 * Per-terminal send modes kept on this device (SPEC §2.5).
 *
 * Like [PinnedAgents], send mode is a local device preference keyed by `machineId/address` and never writes to
 * herdr-core. Unseen terminals default to [SendMode.Steer].
 */
interface SendModes {
    /** Every terminal with an explicit saved mode on this device. */
    val modes: StateFlow<Map<String, SendMode>>

    /**
     * Returns the active mode for [key], defaulting to [SendMode.Steer].
     *
     * @param key the terminal key from [SendModes.key].
     * @return the active [SendMode].
     */
    fun modeFor(key: String): SendMode = modes.value[key] ?: SendMode.Steer

    /**
     * Flips [key] between [SendMode.Steer] and [SendMode.Queue], persists the new choice and returns it.
     *
     * @param key the terminal key from [SendModes.key].
     * @return the new [SendMode].
     */
    fun toggle(key: String): SendMode

    companion object {
        /**
         * Builds the stable preference key for a terminal on a machine, matching [PinnedAgents.key].
         *
         * @param machineId the machine the terminal runs on.
         * @param address the terminal address.
         * @return the preference key.
         */
        fun key(machineId: String, address: String): String = "$machineId/$address"
    }
}

/**
 * [SendModes] backed by a [SendModesStore].
 *
 * @param store where per-terminal modes are persisted.
 */
class DefaultSendModes(private val store: SendModesStore = InMemorySendModesStore()) : SendModes {
    private val state = MutableStateFlow(store.read())

    override val modes: StateFlow<Map<String, SendMode>> = state.asStateFlow()

    override fun toggle(key: String): SendMode = synchronized(this) {
        val next = if (modeFor(key) == SendMode.Queue) SendMode.Steer else SendMode.Queue
        state.value = state.value + (key to next)
        store.write(key, next)
        next
    }
}
