package io.github.werlang.whistl.support

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** A terminal object shaped as hc 0.1.18 sends it (SPEC §5; see `docs/event-shapes.md`). */
fun terminalJson(
    address: String,
    state: String = "live",
    status: String? = null,
    // A space label by default: the Agents list only shows terminals a space holds (0.6.2).
    labels: Map<String, String> = mapOf("whistl.space" to "web"),
    cwd: String? = null,
    title: String = "",
    keep: Boolean = false,
    turn: Long = 0,
    // The explicit name the core was given at run time; `null` is the RPC shape for a terminal it did not name.
    name: String? = address,
    // The top-level label `hc` composes on some paths; the RPC terminal.list carries it inside `labels.where`.
    where: String? = null,
    // The `status.app` identifier of the object status shape, e.g. `claude-code`.
    app: String? = null,
    // The optional foreground object hc reports (observed, not in SPEC §5).
    foreground: JsonObject? = null,
    // The spawning terminal address for a sub-agent, or null for a top-level terminal.
    parent: String? = null,
): JsonObject = JsonObject(
    mapOf<String, JsonElement>(
        "address" to JsonPrimitive(address),
        "name" to (name?.let { JsonPrimitive(it) } ?: JsonNull),
        "argv" to JsonArray(listOf(JsonPrimitive("sh"))),
        "cwd" to (cwd?.let { JsonPrimitive(it) } ?: JsonNull),
        "labels" to JsonObject(labels.mapValues { JsonPrimitive(it.value) }),
        "state" to JsonPrimitive(state),
        "status" to statusJson(status, app),
        "where" to (where?.let { JsonPrimitive(it) } ?: JsonNull),
        "status_ms" to JsonNull,
        "turn" to JsonPrimitive(turn),
        "title" to JsonPrimitive(title),
        "keep" to JsonPrimitive(keep),
        "exit_code" to JsonNull,
        "created_ms" to JsonPrimitive(1794006620358L),
        "finished_ms" to JsonNull,
        "pid" to JsonPrimitive(4242),
        "parent" to (parent?.let { JsonPrimitive(it) } ?: JsonNull),
        "signal" to JsonNull,
        "reason" to JsonNull,
        "foreground" to (foreground ?: JsonNull),
        "cols" to JsonPrimitive(200),
        "rows" to JsonPrimitive(120),
    ),
)

/** A `foreground` object for [terminalJson] and the `foreground` event. */
fun foregroundJson(pid: Long?, name: String?, argv: List<String> = listOf(name ?: ""), cwd: String? = null): JsonObject =
    JsonObject(
        mapOf(
            "pid" to (pid?.let { JsonPrimitive(it) } ?: JsonNull),
            "name" to (name?.let { JsonPrimitive(it) } ?: JsonNull),
            "argv" to JsonArray(argv.map { JsonPrimitive(it) }),
            "cwd" to (cwd?.let { JsonPrimitive(it) } ?: JsonNull),
        ),
    )

/**
 * The `status` value of a terminal in the shapes hc sends: a string, or the object `{"app":…,"state":…}`.
 *
 * @param status the status name, or `null` for a plain program.
 * @param app the `status.app` identifier, which makes the object shape.
 * @return the JSON value.
 */
private fun statusJson(status: String?, app: String?): JsonElement = when {
    app != null -> JsonObject(
        mapOf(
            "app" to JsonPrimitive(app),
            "state" to JsonPrimitive(status ?: "idle"),
        ),
    )
    status != null -> JsonPrimitive(status)
    else -> JsonNull
}

/** A `events.subscribe` reply: the snapshot with its sequence number and the terminals. */
fun eventsSnapshot(seq: Long, terminals: List<JsonObject>): JsonObject = JsonObject(
    mapOf<String, JsonElement>(
        "jsonrpc" to JsonPrimitive("2.0"),
        "result" to JsonObject(
            mapOf<String, JsonElement>(
                "channel" to JsonNull,
                "seq" to JsonPrimitive(seq),
                "terminals" to JsonArray(terminals),
            ),
        ),
    ),
)

/**
 * One `event` notification line: `{"method":"event","params":{type, terminal, seq, data}}`.
 *
 * @param type the event type, for example `finished`.
 * @param terminal the terminal address, or `null` for an event that names none.
 * @param seq the sequence number.
 * @param data the event's `data` object.
 */
fun eventLine(type: String, terminal: String?, seq: Long, data: JsonObject): String = Json.encodeToString(
    JsonObject.serializer(),
    JsonObject(
        mapOf<String, JsonElement>(
            "jsonrpc" to JsonPrimitive("2.0"),
            "method" to JsonPrimitive("event"),
            "params" to JsonObject(
                mapOf<String, JsonElement>(
                    "type" to JsonPrimitive(type),
                    "terminal" to (terminal?.let { JsonPrimitive(it) } ?: JsonNull),
                    "seq" to JsonPrimitive(seq),
                    "data" to data,
                ),
            ),
        ),
    ),
)

/** An events channel that answers `events.subscribe` with [snapshot] and then takes pushed notifications. */
fun snapshotPipe(snapshot: JsonObject): FakeLinePipe = FakeLinePipe { line ->
    push(withId(snapshot, requestIdOf(line)))
}

/** A `data` object with the given entries. */
fun dataOf(vararg entries: Pair<String, JsonElement>): JsonObject = JsonObject(mapOf(*entries))

/**
 * One space as stored in the `whistl` document (SPEC §5).
 *
 * @param id the space id.
 * @param name the name.
 * @param folder the folder.
 * @param pinned the pin state.
 * @param order the order.
 * @param extra unknown fields to store alongside.
 */
fun spaceJson(
    id: String,
    name: String,
    folder: String,
    pinned: Boolean = false,
    order: Int = 0,
    extra: Map<String, JsonElement> = emptyMap(),
): JsonObject = JsonObject(
    extra + mapOf<String, JsonElement>(
        "id" to JsonPrimitive(id),
        "name" to JsonPrimitive(name),
        "folder" to JsonPrimitive(folder),
        "pinned" to JsonPrimitive(pinned),
        "order" to JsonPrimitive(order),
    ),
)

/**
 * A `whistl` document value (SPEC §5): `{ "v": 1, "spaces": [...] }` plus any unknown top-level fields.
 *
 * @param spaces the spaces.
 * @param extra unknown top-level fields.
 */
fun spacesDocJson(spaces: List<JsonObject>, extra: Map<String, JsonElement> = emptyMap()): JsonObject = JsonObject(
    extra + mapOf<String, JsonElement>("v" to JsonPrimitive(1), "spaces" to JsonArray(spaces)),
)

/**
 * One tab of a Herdr desktop space, as its document holds it.
 *
 * @param id the tab id.
 * @param name the tab's own name, or `null` when it has none.
 * @return the tab object.
 */
fun desktopTabJson(id: String, name: String? = null): JsonObject = JsonObject(
    mapOf<String, JsonElement>("id" to JsonPrimitive(id)) +
        (name?.let { mapOf("name" to JsonPrimitive(it)) } ?: emptyMap()),
)

/**
 * One space of the Herdr desktop's document (`herdr-app`).
 *
 * @param id the space id.
 * @param name the space's own name.
 * @param folder the folder, which the desktop may leave empty.
 * @param tabs the tabs the space owns.
 * @return the space object.
 */
fun desktopSpaceJson(
    id: String,
    name: String,
    folder: String,
    tabs: List<JsonObject> = emptyList(),
    extra: Map<String, JsonElement> = emptyMap(),
): JsonObject = JsonObject(
    extra + mapOf(
        "id" to JsonPrimitive(id),
        "name" to JsonPrimitive(name),
        "folder" to JsonPrimitive(folder),
        "tabs" to JsonArray(tabs),
    ),
)

    /** A Herdr desktop document: `{ "spaces": [...] }`. */
fun desktopDocJson(spaces: List<JsonObject>): JsonObject = JsonObject(
    mapOf("spaces" to JsonArray(spaces)),
)

/** A Herdr desktop tab with a `root` tree. */
fun desktopTabWithRootJson(id: String, name: String? = null, root: JsonObject): JsonObject = JsonObject(
    mapOf<String, JsonElement>("id" to JsonPrimitive(id)) +
        (name?.let { mapOf("name" to JsonPrimitive(it)) } ?: emptyMap()) +
        mapOf("root" to root),
)

/** A desktop tab tree node of the given type; `children` is included only when non-empty. */
fun desktopNodeJson(
    id: String,
    type: String,
    content: JsonObject? = null,
    children: List<JsonElement> = emptyList(),
): JsonObject {
    val fields = LinkedHashMap<String, JsonElement>()
    fields["id"] = JsonPrimitive(id)
    fields["type"] = JsonPrimitive(type)
    content?.let { fields["content"] = it }
    if (children.isNotEmpty()) fields["children"] = JsonArray(children)
    return JsonObject(fields)
}

/** A terminal pane block whose `content.terminal` is [address]. */
fun desktopTerminalBlock(id: String, address: String): JsonObject =
    desktopNodeJson(id, "block", JsonObject(mapOf("terminal" to JsonPrimitive(address))))
