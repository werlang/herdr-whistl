package io.github.werlang.whistl.core.rpc

import io.github.werlang.whistl.core.log.Log
import io.github.werlang.whistl.domain.AgentStatus
import io.github.werlang.whistl.domain.CoreMachine
import io.github.werlang.whistl.domain.Foreground
import io.github.werlang.whistl.domain.Terminal
import io.github.werlang.whistl.domain.TerminalState
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * The JSON used to write requests. Strict: each request type is a class with declared fields only.
 *
 * `encodeDefaults = true` writes fixed fields such as `no_parent`. `explicitNulls = false` leaves out an
 * optional field that is `null`, so an unset optional never appears on the wire.
 */
@OptIn(ExperimentalSerializationApi::class)
internal val RequestJson: Json = Json {
    encodeDefaults = true
    explicitNulls = false
}

/**
 * The JSON used to read lines from hc. Lenient: unknown keys are ignored, because hc may add fields.
 */
internal val ResponseJson: Json = Json {
    ignoreUnknownKeys = true
}

// ---- Envelope (both directions) ----

/**
 * An outgoing JSON-RPC 2.0 request. Strict: only `jsonrpc`, `id`, `method` and `params` are ever written.
 */
@Serializable
internal class RpcRequest(
    val jsonrpc: String = "2.0",
    val id: Long,
    val method: String,
    val params: JsonElement,
)

/**
 * One incoming line: a response (has `id`, with `result` or `error`) or a notification (has `method`, no `id`).
 *
 * Lenient: hc may add fields, so unknown keys are ignored.
 */
@Serializable
internal class RpcEnvelope(
    val id: Long? = null,
    val method: String? = null,
    val params: JsonElement? = null,
    val result: JsonElement? = null,
    val error: RpcErrorWire? = null,
)

/** The `error` object of a JSON-RPC response. Lenient: unknown keys are ignored. */
@Serializable
internal class RpcErrorWire(
    val code: Int = 0,
    val message: String = "",
    val data: RpcErrorDataWire? = null,
)

/**
 * The `error.data` object hc sends: a stable `kind` and a `hint` (SPEC §5). Lenient: unknown keys are ignored.
 */
@Serializable
internal class RpcErrorDataWire(
    val kind: String? = null,
    val hint: String? = null,
)

/** Maps a JSON-RPC error to the typed [HcException] for its `kind` (SPEC §5). */
internal fun RpcErrorWire.toException(): HcException {
    val kind = data?.kind
    val hint = data?.hint
    return when {
        kind == "not_found" -> NotFound(message, hint)
        kind == "conflict" -> Conflict(message, hint)
        kind == "spawn_failed" -> SpawnFailed(message, hint)
        kind == "live" -> StillLive(message, hint)
        kind == "blocked" -> Blocked(message, hint)
        kind == "needs_framed" -> NeedsFramed(message, hint)
        kind == "invalid_request" || (kind == null && code == JSON_RPC_INVALID_REQUEST) ->
            InvalidRequest(message, hint)
        else -> Unknown(kind, code, message, hint)
    }
}

/** The JSON-RPC standard code for an invalid request. */
internal const val JSON_RPC_INVALID_REQUEST: Int = -32600

// ---- Request params (strict: declared fields only) ----

/** Params with no fields. Encodes as `{}`. */
@Serializable
internal object NoParams

/** `terminal.list`. Both fields are optional and omitted when unset. */
@Serializable
internal class TerminalListParams(
    val labels: Map<String, String>? = null,
    val all: Boolean? = null,
)

/**
 * `terminal.run`. The fixed flags `no_parent` and `no_notify` are always `true` and cannot be changed by a caller.
 */
@Serializable
internal class TerminalRunParams(
    val argv: List<String>,
    val cwd: String,
    val labels: Map<String, String>,
    val name: String? = null,
    val keep: Boolean? = null,
    @SerialName("no_parent") val noParent: Boolean = true,
    @SerialName("no_notify") val noNotify: Boolean = true,
)

/** `terminal.read`. `lines` is optional: omitted when unset. */
@Serializable
internal class TerminalReadParams(
    val terminal: String,
    val lines: Int? = null,
)

/**
 * `terminal.send`. `force` is sent only when set: hc refuses a blocked program without it (kind `blocked`), and a request
 * without the field must stay byte-for-byte what `send.json` records.
 */
@Serializable
internal class TerminalSendParams(
    val terminal: String,
    val text: String,
    val force: Boolean? = null,
)

/** `terminal.keys`. */
@Serializable
internal class TerminalKeysParams(
    val terminal: String,
    val keys: List<String>,
)

/** `terminal.interrupt`: the terminal id only (`interrupt.json`). */
@Serializable
internal class TerminalInterruptParams(val terminal: String)

/** `terminal.kill`. */
@Serializable
internal class TerminalKillParams(val terminal: String)

/** `terminal.rm`. */
@Serializable
internal class TerminalRmParams(val terminal: String)

/** `terminal.label`. */
@Serializable
internal class TerminalLabelParams(
    val terminal: String,
    val labels: Map<String, String>,
)

/** `machine.exec`. The argv is a list; nothing is built into a shell string here. */
@Serializable
internal class MachineExecParams(val argv: List<String>, val timeout: Double? = null)

/** `doc.get`. */
@Serializable
internal class DocGetParams(val name: String)

/** `doc.set`. `version` is the version the caller last read: a compare-and-set. */
@Serializable
internal class DocSetParams(
    val name: String,
    val value: JsonElement,
    val version: Long,
)

/** `events.subscribe`. The labels filter is optional and omitted when unset. */
@Serializable
internal class EventsSubscribeParams(val labels: Map<String, String>? = null)

// ---- Results and notifications (lenient) ----

/** The `core` object inside `hello`. Lenient: unknown keys are ignored. */
@Serializable
internal class CoreWire(
    val id: String = "",
    val name: String = "",
)

/** `hello` result. `framed` is true once the connection is framed (SPEC §5.1). Lenient: unknown keys are ignored. */
@Serializable
internal class HelloWire(
    val core: CoreWire = CoreWire(),
    val features: List<String> = emptyList(),
    val framed: Boolean = false,
    val generation: Int = 0,
    val methods: List<String> = emptyList(),
    val version: String = "",
)

/** `hello` on a connection that should switch to framed mode: `framed: true` (SPEC §5.1). */
@Serializable
internal class FramedHelloParams(val framed: Boolean)

/**
 * The `display` object of `terminal.attach` and of a FACTS frame (SPEC §5.1). A `null` field is left out, so the core keeps
 * its default for it.
 */
@Serializable
internal class DisplayWire(
    val fg: String? = null,
    val bg: String? = null,
    val cursor: String? = null,
    val cell: List<Int>? = null,
)

/** Converts the viewer's display to its wire form. */
internal fun ViewerDisplay.toWire(): DisplayWire = DisplayWire(
    fg = fg,
    bg = bg,
    cursor = cursor,
    cell = cell?.let { listOf(it.first, it.second) },
)

/**
 * `terminal.attach`. `display`, `history` and `resumed` are optional and left out when unset (SPEC §5.1). `resumed` is set on a
 * re-attach after a dropped stream, so the core keeps the screen the viewer already has (phase 8 r3).
 */
@Serializable
internal class TerminalAttachParams(
    val terminal: String,
    val cols: Int,
    val rows: Int,
    val display: DisplayWire? = null,
    val history: Int? = null,
    val resumed: Boolean? = null,
)

/** `terminal.attach` result: the channel and the terminal. Lenient: unknown keys are ignored. */
@Serializable
internal class AttachWire(
    val channel: Long = 0,
    val terminal: TerminalWire = TerminalWire(),
)

/**
 * A `Terminal` object as hc sends it. Lenient: unknown keys are ignored, because hc may add fields.
 * Converted to the domain [Terminal] by [toDomain].
 */
@Serializable
internal class TerminalWire(
    val address: String = "",
    val name: String? = null,
    val argv: List<String> = emptyList(),
    val cwd: String? = null,
    val labels: Map<String, String> = emptyMap(),
    val state: String? = null,
    /** A string, or for an agent that reports its app an object `{"app":…,"state":…}`: see [statusOf]. */
    val status: JsonElement? = null,
    val turn: Long = 0,
    @SerialName("exit_code") val exitCode: Int? = null,
    @SerialName("created_ms") val createdMs: Long? = null,
    @SerialName("finished_ms") val finishedMs: Long? = null,
    val title: String? = null,
    val pid: Long? = null,
    val signal: Int? = null,
    val reason: String? = null,
    val keep: Boolean = false,
    /**
     * The `space / tab` text some hc paths put at the top level; the RPC's `terminal.list` carries it in `labels.where`.
     * Kept raw so an object or array in a variant this app does not know cannot make it drop the whole terminal.
     */
    val where: JsonElement? = null,
    /**
     * The foreground process, when hc reports one. Kept raw: the object is optional, may be partial, and a shape this app
     * does not know must never drop the whole terminal (see [foregroundOf]).
     */
    val foreground: JsonElement? = null,
    /** The address of the terminal that spawned this sub-agent, or `null` for a top-level terminal. */
    val parent: String? = null,
)

/** A `machine` object inside `terminal.list` and `machine.list`. Lenient: unknown keys are ignored. */
@Serializable
internal class MachineWire(
    val id: String = "",
    val name: String = "",
    val host: String = "",
    val target: String = "",
    val state: String = "",
    val version: String? = null,
    val session: String? = null,
    val temporary: Boolean = false,
    val via: Boolean = false,
)

/** `terminal.list` result. Lenient: unknown keys are ignored. */
@Serializable
internal class TerminalListWire(
    /** Kept raw: each entry is decoded on its own by [decodeTerminals], so one bad entry drops only itself (phase 7 r5). */
    val terminals: List<JsonElement> = emptyList(),
    val machines: List<MachineWire> = emptyList(),
    @SerialName("hidden_finished") val hiddenFinished: Int = 0,
)

/** `machine.list` result. Lenient: unknown keys are ignored. */
@Serializable
internal class MachineListWire(
    val machines: List<MachineWire> = emptyList(),
)

/** `terminal.read` result. Lenient: unknown keys are ignored. */
@Serializable
internal class TerminalReadWire(
    val text: String = "",
    val complete: Boolean = false,
    val how: String? = null,
)

/** `terminal.send` result. Lenient: unknown keys are ignored. */
@Serializable
internal class TerminalSendWire(
    /**
     * Kept raw because herdr-core answers two shapes: `"started": null` when the recorded fixture was
     * taken and `"started": true` from 0.1.14 (seen on device, 0.3.0). Only a numeric value is a start
     * time; a boolean is a flag with no timestamp.
     */
    val started: JsonElement? = null,
    val status: String? = null,
    val turn: Long = 0,
)

/** `terminal.keys` result. Lenient: unknown keys are ignored. */
@Serializable
internal class TerminalKeysWire(
    val status: String? = null,
    val turn: Long = 0,
)

/** `terminal.interrupt` result (`interrupt.json`). Lenient: unknown keys are ignored. */
@Serializable
internal class TerminalInterruptWire(
    val key: String = "",
    val outcome: String = "",
)

/** `terminal.rm` result. Lenient: unknown keys are ignored. */
@Serializable
internal class TerminalRemovedWire(
    val removed: String = "",
)

/**
 * `machine.exec` result. `stdout` and `stderr` are base64 (SPEC §5). Lenient: unknown keys are ignored.
 */
@Serializable
internal class MachineExecWire(
    val code: Int? = 0,
    val stdout: String = "",
    val stderr: String = "",
    @SerialName("timed_out") val timedOut: Boolean = false,
    val truncated: Boolean = false,
)

/** `doc.get` result. `value` is `null` when the document was never written. Lenient: unknown keys are ignored. */
@Serializable
internal class DocGetWire(
    val value: JsonElement? = null,
    val version: Long = 0,
)

/** `doc.set` result. Lenient: unknown keys are ignored. */
@Serializable
internal class DocSetWire(
    val version: Long = 0,
)

/** `events.subscribe` snapshot. Lenient: unknown keys are ignored. */
@Serializable
internal class SubscribeWire(
    val seq: Long = 0,
    /** Kept raw: each entry is decoded on its own by [decodeTerminals], so one bad entry drops only itself (phase 7 r5). */
    val terminals: List<JsonElement> = emptyList(),
)

/**
 * The `params` of an `event` notification: `type`, `terminal`, `seq`, `data`. Lenient: unknown keys are ignored.
 * `type` may be a value this client does not know; [HcEvent] keeps those as `Unknown`.
 */
@Serializable
internal class EventWire(
    val type: String = "",
    val terminal: String? = null,
    val seq: Long? = null,
    val data: JsonObject? = null,
)

// ---- Mapping to the domain ----

/**
 * The status name in a wire `status` value. hc sends a plain string (`"idle"`), or for an agent that reports its app an
 * object `{"app":"claude-code","state":"idle"}` (phase 7 r5: the string-only type made the whole events snapshot fail to
 * decode). The name is read from the string, or from the object's `state`; anything else is `null`.
 *
 * @param value the `status` member, or `null` when absent.
 * @return the status name, for [AgentStatus.fromWire].
 */
internal fun statusOf(value: JsonElement?): String? = when (value) {
    is JsonPrimitive -> value.takeIf { it.isString }?.content
    is JsonObject -> (value["state"] as? JsonPrimitive)?.takeIf { it.isString }?.content
    else -> null
}

/**
 * The `status.app` identifier in a wire `status` value, when hc sends the object shape. It names the agent (`claude-code`,
 * `codex`, …) for the terminal-name fallback; a plain status string has no app.
 *
 * @param value the `status` member, or `null` when absent.
 * @return the app identifier, or `null`.
 */
internal fun appOf(value: JsonElement?): String? =
    (value as? JsonObject)?.get("app")?.let { (it as? JsonPrimitive)?.takeIf { prim -> prim.isString }?.content }

/**
 * The top-level `where` when it is a JSON string; any other shape is treated as absent, so `labels.where` still decides.
 *
 * @param value the raw `where` member.
 * @return the text, or `null`.
 */
internal fun whereOf(value: JsonElement?): String? =
    (value as? JsonPrimitive)?.takeIf { it.isString }?.content

/**
 * The optional `foreground` object of a terminal, read tolerantly (SPEC §5). A missing object, an object with no
 * recognisable field, or a value of another shape gives `null`; a partial object keeps the fields it does have. This never
 * throws, so an unexpected foreground shape cannot drop the terminal entry that carries it.
 *
 * @param value the raw `foreground` member.
 * @return the foreground process, or `null`.
 */
internal fun foregroundOf(value: JsonElement?): Foreground? {
    val obj = value as? JsonObject ?: return null
    val pid = (obj["pid"] as? JsonPrimitive)?.longOrNull
    val name = (obj["name"] as? JsonPrimitive)?.takeIf { it.isString }?.content
    val cwd = (obj["cwd"] as? JsonPrimitive)?.takeIf { it.isString }?.content
    val argv = (obj["argv"] as? JsonArray)?.mapNotNull {
        (it as? JsonPrimitive)?.takeIf { prim -> prim.isString }?.content
    } ?: emptyList()
    val foreground = Foreground(pid = pid, name = name, argv = argv, cwd = cwd)
    val empty = foreground.pid == null && foreground.name == null && foreground.argv.isEmpty() && foreground.cwd == null
    return foreground.takeUnless { empty }
}

/** The decoded terminals of one result, and how many of its entries were skipped (see [decodeTerminals]). */
internal data class TerminalDecode(val terminals: List<Terminal>, val skipped: Int)

/**
 * The terminals of a `terminal.list`, `events.subscribe` or `missed` result, each entry decoded on its own (phase 7 r5
 * amendment U4). An entry that does not decode is skipped and counted; the others are kept, so one unexpected field in one
 * terminal never empties a machine's agent list. The log holds the exception's class name only, never the entry.
 *
 * @param entries the raw `terminals` entries, in order.
 * @return the decoded terminals, in order, and the number of entries that did not decode.
 */
internal fun decodeTerminals(entries: List<JsonElement>): TerminalDecode {
    val terminals = ArrayList<Terminal>(entries.size)
    var skipped = 0
    for (entry in entries) {
        try {
            terminals += ResponseJson.decodeFromJsonElement(TerminalWire.serializer(), entry).toDomain()
        } catch (e: SerializationException) {
            skipped++
            Log.w(TAG, "skipped a terminal entry: ${e::class.java.simpleName}")
        } catch (e: IllegalArgumentException) {
            skipped++
            Log.w(TAG, "skipped a terminal entry: ${e::class.java.simpleName}")
        }
    }
    return TerminalDecode(terminals, skipped)
}

private const val TAG: String = "Whistl.rpc"

/** Converts a wire terminal to the domain [Terminal]. Unknown state and status values become `null`. */
internal fun TerminalWire.toDomain(): Terminal = Terminal(
    address = address,
    name = name,
    argv = argv,
    cwd = cwd,
    labels = labels,
    state = TerminalState.fromWire(state),
    status = AgentStatus.fromWire(statusOf(status)),
    turn = turn,
    exitCode = exitCode,
    createdMs = createdMs,
    finishedMs = finishedMs,
    title = title,
    pid = pid,
    signal = signal,
    reason = reason,
    keep = keep,
    where = whereOf(where),
    agentApp = appOf(status),
    foreground = foregroundOf(foreground),
    parent = parent,
)

/** Converts a wire machine to the domain [CoreMachine]. */
internal fun MachineWire.toDomain(): CoreMachine = CoreMachine(
    id = id,
    name = name,
    host = host,
    target = target,
    state = state,
    version = version,
    session = session,
    temporary = temporary,
    via = via,
)
