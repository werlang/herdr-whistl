package io.github.werlang.whistl.data

import io.github.werlang.whistl.core.rpc.HcEvent
import io.github.werlang.whistl.core.rpc.TerminalEventKind
import io.github.werlang.whistl.core.rpc.appOf
import io.github.werlang.whistl.core.rpc.decodeTerminals
import io.github.werlang.whistl.core.rpc.statusOf
import io.github.werlang.whistl.domain.Agent
import io.github.werlang.whistl.domain.AgentStatus
import io.github.werlang.whistl.domain.Foreground
import io.github.werlang.whistl.domain.Terminal
import io.github.werlang.whistl.domain.TerminalState
import io.github.werlang.whistl.domain.terminalDisplayName
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/**
 * An agent as the agents list shows it: the terminal, the machine it runs on, and the space it matches (SPEC §1).
 *
 * The name is `MachineAgent` because the domain [Agent] carries only the terminal; the machine and the matched space
 * are added here, and `domain/` is not changed for them.
 *
 * @property machineId the machine the agent runs on.
 * @property agent the agent (its terminal).
 * @property space the matched space, or `null` for "No space".
 * @property tabName the non-blank name of the desktop tab the terminal resolves to, or `null` when it is in no tab or
 *   the tab has no non-blank name.
 * @property herdrSpaceName the raw desktop name of the space, for the `where` prefix even after a Whistl Rename.
 */
data class MachineAgent(
    val machineId: String,
    val agent: Agent,
    val space: SpaceRecord?,
    /**
     * When this agent last appeared or changed lifecycle `state` or `status` on this device (metadata-only churn such as
     * `title`, `foreground`, `turn`, `keep`, `labels`, or `agentApp` is ignored): the recency the list sorts by.
     */
    val updatedMs: Long = 0L,
    val tabName: String? = null,
    val herdrSpaceName: String? = null,
) {
    /** The matched space's id, or `null` for "No space". */
    val spaceId: String?
        get() = space?.id

    /** The name every surface shows, with the desktop tab and the raw Herdr space name in the rule (SPEC §1). */
    val displayName: String
        get() = terminalDisplayName(agent.terminal, tabName, herdrSpaceName ?: space?.name)
}

/**
 * Applies one events-channel event to the terminals of one machine (SPEC §5, round p3r2).
 *
 * The reducer is pure: it returns a new map and never changes its input. Each rule carries the status of its shape in
 * `docs/event-shapes.md`: observed, recorded, synthetic or assumed. The statuses here match that file.
 *
 * - created (observed): the full terminal object is added under its address, unless it is a folder probe ([isProbe]).
 * - labels (observed): the full label map replaces the old one. A terminal that now carries the probe label leaves the map.
 * - keep (observed): `keep` changes.
 * - title (observed): `title` changes.
 * - status (assumed): `status` changes; an unknown or null value becomes null.
 * - turn (assumed): `turn` changes.
 * - size (assumed): nothing the app models changes.
 * - foreground (observed): the foreground process changes. A field the event omits keeps the old value, and an explicit
 *   `null` clears it. An empty event changes nothing, and a `{"foreground": null}` body clears the whole object. A restart
 *   clears it too, because the old PID no longer names a process.
 * - finished (observed): state finished, with `exit_code`, `finished_ms`, `reason` and `signal`.
 * - removed (observed): the terminal leaves the map.
 * - lost (assumed): state finished with reason `lost`. The shape carries no fields, so this is the documented choice.
 * - restarted (assumed): state live again; exit code, finish time, reason and the stale foreground PID are cleared.
 * - missed (synthetic): when `data.terminals` is an array, it replaces the whole map with the snapshot, decoded by the subscribe
 *   result's wire type, without any probe. Without it, nothing changes.
 * - heartbeat (recorded): no change; its line resets the watchdog. doc (recorded): no change here; the repository re-reads the
 *   document. Unknown types: no change.
 *
 * An event for an address not in the map changes nothing, and malformed data never throws.
 */
object AgentEventReducer {
    /**
     * Applies [event] to [terminals].
     *
     * @param terminals the terminals of one machine, keyed by address.
     * @param event the parsed event.
     * @return the terminals after the event.
     */
    fun apply(terminals: Map<String, Terminal>, event: HcEvent): Map<String, Terminal> = when (event) {
        is HcEvent.TerminalChanged -> applyTerminal(terminals, event)
        is HcEvent.LabelsChanged -> if (event.labels.containsKey(PROBE_LABEL)) {
            terminals - event.terminal
        } else {
            terminals[event.terminal]
                ?.let { terminals + (event.terminal to it.copy(labels = event.labels)) }
                ?: terminals
        }

        is HcEvent.Missed -> snapshotOf(event.data)?.filterValues { !it.isProbe() } ?: terminals
        is HcEvent.DocChanged, is HcEvent.Heartbeat, is HcEvent.Unknown -> terminals
    }

    private fun applyTerminal(terminals: Map<String, Terminal>, event: HcEvent.TerminalChanged): Map<String, Terminal> {
        val address = event.terminal
        val data = event.data
        when (event.kind) {
            TerminalEventKind.Created -> return createdTerminal(address, data)
                ?.takeUnless { it.isProbe() }
                ?.let { terminals + (address to it) }
                ?: terminals

            TerminalEventKind.Removed -> return terminals - address
            else -> Unit
        }
        val current = terminals[address] ?: return terminals
        val updated = when (event.kind) {
            TerminalEventKind.Keep -> current.copy(keep = data.boolean("keep") ?: current.keep)
            TerminalEventKind.Title -> current.copy(title = data.string("title") ?: current.title)
            TerminalEventKind.Status -> {
                // Accept both nested `{"status": ...}` and flat `{"app": ..., "state": ...}` status event payloads.
                // An empty event payload leaves the existing status untouched instead of wiping it to null.
                val hasStatusKey = data.containsKey("status")
                val raw = when {
                    hasStatusKey -> data["status"]
                    data.containsKey("state") -> data
                    else -> null
                }
                if (!hasStatusKey && raw == null) {
                    current
                } else {
                    current.copy(
                        status = AgentStatus.fromWire(statusOf(raw)),
                        // A status event can carry the object form for the first time; a string/state-only event keeps the app known.
                        agentApp = appOf(raw) ?: current.agentApp,
                    )
                }
            }
            TerminalEventKind.Turn -> current.copy(turn = data.long("turn") ?: current.turn)
            TerminalEventKind.Foreground -> current.copy(foreground = foregroundAfter(data, current.foreground))
            TerminalEventKind.Finished -> current.copy(
                state = TerminalState.Finished,
                exitCode = data.int("exit_code"),
                finishedMs = data.long("finished_ms"),
                reason = data.string("reason"),
                signal = data.int("signal"),
                // The process that was in front is gone; a stale PID must not start a transcript read.
                foreground = null,
            )

            TerminalEventKind.Lost -> current.copy(state = TerminalState.Finished, reason = "lost", foreground = null)
            TerminalEventKind.Restarted -> current.copy(
                state = TerminalState.Live,
                exitCode = null,
                finishedMs = null,
                reason = null,
                // A restarted terminal has the same address and a new process: the old foreground PID is stale.
                foreground = null,
            )

            TerminalEventKind.Size -> return terminals
            TerminalEventKind.Created, TerminalEventKind.Removed -> return terminals
        }
        return terminals + (address to updated)
    }

    /** The terminal from a `created` event's full object, or `null` when the object does not decode. */
    private fun createdTerminal(address: String, data: JsonObject): Terminal? =
        decodeTerminals(listOf(data)).terminals.firstOrNull()?.copy(address = address)

    /**
     * The terminals of a `missed` snapshot, keyed by address, decoded with the subscribe result's wire type (phase 6 P0-5). `null`
     * when the event carries no `terminals` array, or it does not decode: then nothing changes.
     */
    private fun snapshotOf(data: JsonObject): Map<String, Terminal>? {
        val entries = data["terminals"] as? JsonArray ?: return null
        return decodeTerminals(entries.toList()).terminals.associateBy { it.address }
    }

    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun JsonObject.long(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull

    private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull

    private fun JsonObject.boolean(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull

    /**
     * The foreground object after a `foreground` event. hc sends the object itself as `data`; a nested `foreground` field
     * is accepted too, and an explicit `null` there clears the whole object. Every absent field keeps its previous value,
     * so a partial event never erases the PID or the name it did not mention.
     *
     * @param data the event's data object.
     * @param current the foreground before the event, or `null`.
     * @return the foreground after the event, or `null` when it was cleared.
     */
    private fun foregroundAfter(data: JsonObject, current: Foreground?): Foreground? {
        if (data.containsKey("foreground") && data["foreground"] is JsonNull) return null
        val patch = (data["foreground"] as? JsonObject) ?: data
        if (patch.isEmpty()) return current
        val next = Foreground(
            pid = patch.longOrKeep("pid", current?.pid),
            name = patch.stringOrKeep("name", current?.name),
            argv = patch.argvOrKeep("argv", current?.argv.orEmpty()),
            cwd = patch.stringOrKeep("cwd", current?.cwd),
        )
        return next.takeUnless {
            it.pid == null && it.name == null && it.argv.isEmpty() && it.cwd == null
        }
    }

    /** A present numeric value replaces [current]; an absent or wrong-typed one keeps it, and an explicit null clears it. */
    private fun JsonObject.longOrKeep(key: String, current: Long?): Long? = when (val value = this[key]) {
        null -> current
        JsonNull -> null
        is JsonPrimitive -> value.longOrNull ?: current
        else -> current
    }

    /** A present string replaces [current]; an absent or wrong-typed one keeps it, and an explicit null clears it. */
    private fun JsonObject.stringOrKeep(key: String, current: String?): String? = when (val value = this[key]) {
        null -> current
        JsonNull -> null
        is JsonPrimitive -> if (value.isString) value.content else current
        else -> current
    }

    /** A present string array replaces [current]; an absent or wrong-typed one keeps it, and an explicit null clears it. */
    private fun JsonObject.argvOrKeep(key: String, current: List<String>): List<String> = when (val value = this[key]) {
        null -> current
        JsonNull -> emptyList()
        is JsonArray -> value.mapNotNull {
            (it as? JsonPrimitive)?.takeIf { prim -> prim.isString }?.content
        }

        else -> current
    }
}

/**
 * Whether the terminal counts as waiting for the user: it is live and its status is `blocked`. This is the one rule the
 * Agents badge counts (SPEC §2), and the screen uses it to place agents too.
 *
 * A finished program cannot be waiting, so a finished terminal whose last status was `blocked` does not count. Neither
 * does a terminal whose state is unknown. The reducer keeps the status on `finished`, so the status alone is not enough.
 *
 * @return `true` when the terminal is live and blocked.
 */
fun Terminal.isWaitingForUser(): Boolean = state == TerminalState.Live && status == AgentStatus.Blocked

/**
 * The agents the screens count and list (0.7.3).
 *
 * A finished terminal keeps no screen: opening it shows a black pane with nothing to send. The core keeps them until the
 * desktop app removes them, so every screen drops them here instead of counting agents nobody can use.
 *
 * @return the agents whose terminal is live.
 */
fun List<MachineAgent>.withLiveTerminal(): List<MachineAgent> =
    filter { it.agent.terminal.state == TerminalState.Live }

/**
 * The order the agents screen shows (SPEC §2.4). Agents that need attention (`Live` and `Blocked`, or `Error`) come
 * first, then the other live terminals, then the finished ones; within each band, the most recent order-significant
 * update (`-updatedMs`) comes first, preserving input order on ties.
 *
 * @param agents the agents in any order.
 * @return the agents sorted for the screen.
 */
fun sortForAgentsScreen(agents: List<MachineAgent>): List<MachineAgent> =
    agents.sortedWith(
        compareBy(
            { attentionRank(it) },
            { if (it.agent.terminal.state == TerminalState.Live) 0 else 1 },
            { -it.updatedMs },
        ),
    )

/**
 * Whether an agent wants the user's eyes, before anything else on the list: a blocked agent is waiting for an answer and
 * an errored one is broken. Everything else is ranked the same, and the order inside a rank is recency.
 *
 * @param agent the agent.
 * @return 0 for "needs you", 1 for the rest.
 */
fun attentionRank(agent: MachineAgent): Int = when {
    agent.agent.terminal.isWaitingForUser() -> 0
    agent.agent.terminal.status == AgentStatus.Error -> 0
    else -> 1
}

/**
 * The screen's order, with the agents the user pinned first.
 *
 * A pin is stronger than a status: an agent pinned on purpose stays where the user put it, and the rest keeps the order
 * of [sortForAgentsScreen] (phase 9, SPEC §2.4).
 *
 * @param pinned the pinned keys, as [PinnedAgents.key] builds them.
 */
fun sortWithPinned(agents: List<MachineAgent>, pinned: Set<String>): List<MachineAgent> {
    if (pinned.isEmpty()) return sortForAgentsScreen(agents)
    val (yes, no) = agents.partition { PinnedAgents.key(it.machineId, it.agent.terminal.address) in pinned }
    return sortForAgentsScreen(yes) + sortForAgentsScreen(no)
}

/**
 * The screen rank of a status: lower shows first. Blocked 0, working 1, done 2, idle 3, error 4, no status 5.
 *
 * @param status the agent's status, or `null` for a plain program.
 * @return the rank.
 */
fun rank(status: AgentStatus?): Int = when (status) {
    AgentStatus.Blocked -> 0
    AgentStatus.Working -> 1
    AgentStatus.Done -> 2
    AgentStatus.Idle -> 3
    AgentStatus.Error -> 4
    null -> 5
}
