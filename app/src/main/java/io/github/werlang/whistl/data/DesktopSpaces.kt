package io.github.werlang.whistl.data

import io.github.werlang.whistl.domain.Agent
import io.github.werlang.whistl.domain.Terminal
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The document the Herdr desktop app keeps its spaces in, on the same core (0.7.3).
 *
 * It is the single source of truth for spaces: Whistl reads and writes it directly via compare-and-set, and every write keeps
 * each space raw (see [HerdrDocument]) so `tabs`, per-tab `root` and unknown fields survive.
 */
const val HERDR_DOCUMENT: String = "herdr-app"

/**
 * One space of the desktop's document.
 *
 * @property id the desktop's space id, `sp` followed by 32 hex characters.
 * @property name the name shown in the desktop app. A blank or missing name follows the desktop's naming rule: the last
 *   path segment of a non-blank [folder], and the id only when both name and folder are blank.
 * @property folder the folder the space points at, as typed there; `""` when the desktop has none for it.
 * @property pinned whether `spaces-plus.pinned` is `true`; absent or `false` is unpinned.
 */
data class DesktopSpace(
    val id: String,
    val name: String,
    val folder: String,
    val pinned: Boolean = false,
)

/**
 * One tab of a desktop space.
 *
 * @property spaceId the space that owns the tab.
 * @property name the tab's own name, or `null` when the desktop did not give it one.
 */
data class DesktopTab(val spaceId: String, val name: String?)

/**
 * Reads the spaces out of the desktop's document.
 *
 * A document that is missing, not an object, or holds no `spaces` array yields nothing. A space without an id is skipped:
 * it has no identity to keep. The folder is optional — on rpi5 the desktop keeps every space with `folder: ""` — and a
 * space with no name follows the desktop's naming rule: the last path segment of a non-blank folder, else its id when the
 * folder is blank too. Nothing throws: this document belongs to another app, and its shape is not this app's to enforce.
 *
 * @param value the `value` of `doc.get` for [HERDR_DOCUMENT], or `null`.
 * @return the desktop's spaces, in its order.
 */
fun parseDesktopSpaces(value: JsonElement?): List<DesktopSpace> {
    val root = value as? JsonObject ?: return emptyList()
    val spaces = root["spaces"] as? JsonArray ?: return emptyList()
    return spaces.mapNotNull { element ->
        val space = element as? JsonObject ?: return@mapNotNull null
        val id = space.text("id")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val folder = space.text("folder").orEmpty()
        val name = space.text("name")?.takeIf { it.isNotBlank() }
            ?: folder.takeIf { it.isNotBlank() }?.let(::defaultSpaceName)
            ?: id
        DesktopSpace(id = id, name = name, folder = folder, pinned = isPinned(space))
    }
}

/**
 * Reads the desktop's tabs out of its document.
 *
 * Every space may hold `tabs`, each with an id and usually a name. A terminal the desktop starts in a tab carries
 * `herdr.tab=<tab id>`, so this map resolves it to the space that owns the tab and to the name the user sees there. A tab of
 * a space without an id, a tab without an id, and a document of another shape are skipped; nothing throws.
 *
 * @param value the `value` of `doc.get` for [HERDR_DOCUMENT], or `null`.
 * @return each tab, keyed by tab id.
 */
fun parseDesktopTabs(value: JsonElement?): Map<String, DesktopTab> {
    val root = value as? JsonObject ?: return emptyMap()
    val spaces = root["spaces"] as? JsonArray ?: return emptyMap()
    val tabs = LinkedHashMap<String, DesktopTab>()
    for (element in spaces) {
        val space = element as? JsonObject ?: continue
        val spaceId = space.text("id")?.takeIf { it.isNotBlank() } ?: continue
        val spaceTabs = space["tabs"] as? JsonArray ?: continue
        for (tabElement in spaceTabs) {
            val tab = tabElement as? JsonObject ?: continue
            val tabId = tab.text("id")?.takeIf { it.isNotBlank() } ?: continue
            val name = tab.text("name")?.takeIf { it.isNotBlank() }
            tabs[tabId] = DesktopTab(spaceId = spaceId, name = name)
        }
    }
    return tabs
}

/** A string member of a desktop document object; a number, boolean, object or array is not text and reads as absent. */
private fun JsonObject.text(key: String): String? =
    (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content

/**
 * The tab-to-space map of [parseDesktopTabs].
 *
 * @param value the `value` of `doc.get` for [HERDR_DOCUMENT], or `null`.
 * @return the parent space id of each tab, keyed by tab id.
 */
fun parseDesktopTabSpaces(value: JsonElement?): Map<String, String> =
    parseDesktopTabs(value).mapValues { (_, tab) -> tab.spaceId }

/**
 * The desktop tab each terminal pane block belongs to, read from the tabs' `root` trees.
 *
 * Each tab's `root` is a tree of nodes (`row`, `column`, `block`) linked by `children`; a pane is a `block` whose
 * `content.terminal` names the terminal address. The map is keyed by terminal address and keeps the first tab that
 * holds it. A malformed node, tab or space is skipped, and a document of another shape yields the empty map; nothing
 * throws.
 *
 * @param value the `value` of `doc.get` for [HERDR_DOCUMENT], or `null`.
 * @return each terminal pane's tab id, keyed by the terminal address.
 */
fun parseDesktopTerminalTabs(value: JsonElement?): Map<String, String> {
    val root = value as? JsonObject ?: return emptyMap()
    val spaces = root["spaces"] as? JsonArray ?: return emptyMap()
    val result = LinkedHashMap<String, String>()
    for (spaceElement in spaces) {
        val space = spaceElement as? JsonObject ?: continue
        val tabs = space["tabs"] as? JsonArray ?: continue
        for (tabElement in tabs) {
            val tab = tabElement as? JsonObject ?: continue
            val tabId = tab.text("id")?.takeIf { it.isNotBlank() } ?: continue
            val tabRoot = tab["root"] as? JsonObject ?: continue
            collectTerminalTabs(tabRoot, tabId, result)
        }
    }
    return result
}

/** Walks one tab's `root` tree depth-first, recording each terminal pane's first tab. */
private fun collectTerminalTabs(node: JsonObject, tabId: String, result: MutableMap<String, String>) {
    if (node.text("type") == "block") {
        val terminal = (node["content"] as? JsonObject)?.text("terminal")?.takeIf { it.isNotBlank() }
        if (terminal != null) result.putIfAbsent(terminal, tabId)
    }
    val children = node["children"] as? JsonArray ?: return
    for (child in children) {
        val childObject = child as? JsonObject ?: continue
        collectTerminalTabs(childObject, tabId, result)
    }
}

/**
 * Which Herdr desktop tab holds [terminal] (SPEC §1, §2.4).
 *
 * The terminal's own pane block in a tab's `root` wins, matched by its exact address in [terminalTabs]. Otherwise a
 * top-level terminal's `herdr.tab` label names its tab by id, but only when the tab exists in [knownTabIds]. A
 * sub-agent (`parent` set) never resolves to its parent's tab.
 *
 * @param terminal the terminal to resolve.
 * @param terminalTabs the tab of each terminal pane, from [parseDesktopTerminalTabs].
 * @param knownTabIds the tab ids the machine's desktop document holds.
 * @return the tab id, or `null` when the terminal is in no desktop tab.
 */
fun agentTabId(
    terminal: Terminal,
    terminalTabs: Map<String, String>,
    knownTabIds: Set<String>,
): String? {
    terminalTabs[terminal.address]?.takeIf { it.isNotBlank() }?.let { return it }
    if (terminal.parent != null) return null
    val label = terminal.labels[Agent.HERDR_TAB_LABEL]?.takeIf { it.isNotBlank() } ?: return null
    return label.takeIf { it in knownTabIds }
}

/**
 * The desktop's spaces that this app does not have yet.
 *
 * Only the id decides: a space is already here when its id is here. The folder does not, because the desktop may keep
 * several spaces on the same folder — each of them is a space of its own there, and dropping all but one would hide the
 * others and their terminals. Adopted spaces are appended in the desktop's order, so the document reads in the order the
 * user made them.
 *
 * @param own the spaces this app's document holds.
 * @param desktop the spaces of the desktop's document.
 * @return the records to add, empty when there is nothing new.
 */
fun adoptedSpaces(own: List<SpaceRecord>, desktop: List<DesktopSpace>): List<SpaceRecord> {
    val ids = own.map { it.id }.toSet()
    return indexDesktopSpaces(desktop.filterNot { it.id in ids })
        .values
        .mapIndexed { index, space ->
            SpaceRecord(
                id = space.id,
                name = space.name,
                folder = space.folder,
                pinned = space.pinned,
                order = own.size + index,
                herdrName = space.name,
                nameOverride = false,
            )
        }
}

/**
 * The records of spaces the desktop document also has, with the desktop's current folder and, unless the user renamed the
 * space here, its current name.
 *
 * A space is desktop-backed when its id is in the desktop's document. The folder is always taken from there: this app has no
 * action to edit an existing folder, so a desktop change (including to `""`) is the only source, and the same id must not
 * keep a stale path that would match by `cwd`. Pinned state and order stay the user's.
 *
 * `nameOverride` is the explicit Rename marker. When it is set, the name and the rest of the record are left alone. Without
 * it, the name follows the desktop — including for a record made before this marker existed. That legacy case cannot be told
 * apart from an old imported name, so the desktop name wins on the first refresh; a Rename made after the upgrade is marked
 * and never overwritten. A duplicate id in the desktop document keeps the first entry, the same rule [adoptedSpaces] uses, so
 * a repeated refresh cannot alternate between two names.
 *
 * @param own the spaces this app's document holds.
 * @param desktop the spaces of the desktop's document.
 * @return the records to keep, in the same order.
 */
fun syncDesktopSpaces(own: List<SpaceRecord>, desktop: List<DesktopSpace>): List<SpaceRecord> {
    val byId = indexDesktopSpaces(desktop)
    return own.map { record ->
        val source = byId[record.id] ?: return@map record
        if (record.nameOverride) {
            if (record.folder == source.folder) record else record.copy(folder = source.folder)
        } else {
            record.copy(name = source.name, folder = source.folder, herdrName = source.name)
        }
    }
}

/**
 * Indexes desktop spaces by id with the first entry winning, the same rule [adoptedSpaces] and [syncDesktopSpaces] use, so a
 * duplicated id cannot alternate between two names across reads.
 *
 * @param desktop the spaces of the desktop's document, in its order.
 * @return the first space of each id.
 */
fun indexDesktopSpaces(desktop: List<DesktopSpace>): Map<String, DesktopSpace> {
    val byId = LinkedHashMap<String, DesktopSpace>()
    for (space in desktop) byId.putIfAbsent(space.id, space)
    return byId
}
