package io.github.werlang.whistl.data

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/** The object key the spaces-plus mod reads and writes inside a space of [HERDR_DOCUMENT]. */
const val SPACES_PLUS_KEY: String = "spaces-plus"

/** The pin flag inside [SPACES_PLUS_KEY]; absent or `false` means unpinned. */
const val SPACES_PLUS_PINNED_KEY: String = "pinned"

/**
 * The folder the desktop's spaces-plus mod locks for a pinned space, inside [SPACES_PLUS_KEY]. Absent, blank or another
 * type means no locked folder, and a value while unpinned is ignored.
 */
const val SPACES_PLUS_LOCKED_FOLDER_KEY: String = "locked_folder"

/**
 * One space object of [HERDR_DOCUMENT], kept as the raw JSON object so every field this app does not touch — `tabs`,
 * per-tab `root`, unknown tab fields, another mod's keys inside `spaces-plus`, and any unknown space field — survives every
 * read-modify-write unchanged.
 *
 * @property raw the space object exactly as the document holds it.
 */
@JvmInline
value class HerdrSpace(val raw: JsonObject) {
    /** The space id, or `null` when the object has no non-blank string id. */
    val id: String?
        get() = raw.string("id")?.takeIf { it.isNotBlank() }

    /** The folder as stored, or `""` when absent or not a string. */
    val folder: String
        get() = raw.string("folder").orEmpty()

    /**
     * The name to show: the stored non-blank name, else the desktop's naming rule for an unnamed space ([defaultSpaceName]
     * of a non-blank folder, so `~/code/web-app` is `web-app`), else the id when both name and folder are blank.
     */
    val name: String
        get() = raw.string("name")?.takeIf { it.isNotBlank() }
            ?: folder.takeIf { it.isNotBlank() }?.let(::defaultSpaceName)
            ?: id.orEmpty()

    /** Pinned iff `spaces-plus.pinned` is the boolean `true`; absent, `false`, or another type is unpinned. */
    val pinned: Boolean
        get() = isPinned(raw)

    /**
     * The folder the desktop locked for this space: the non-blank string `spaces-plus.locked_folder`, only while [pinned]
     * is `true`. Absent, blank, or another type is `null`.
     */
    val lockedFolder: String?
        get() = if (!pinned) {
            null
        } else {
            (raw[SPACES_PLUS_KEY] as? JsonObject)
                ?.string(SPACES_PLUS_LOCKED_FOLDER_KEY)
                ?.takeIf { it.isNotBlank() }
        }

    /**
     * The same raw object with `name` replaced and every other field kept.
     *
     * @param name the new name.
     * @return the updated space object.
     */
    fun withName(name: String): HerdrSpace = HerdrSpace(JsonObject(raw + ("name" to JsonPrimitive(name))))

    /**
     * The same raw object with `spaces-plus.pinned` set and every other field, including unknown keys inside
     * `spaces-plus`, kept. When the pin state changes, any `spaces-plus.locked_folder` is removed in the same write so a
     * folder locked under an earlier pin cannot return on a later one; pinning an already pinned space leaves it.
     *
     * @param pinned the new pin state.
     * @return the updated space object.
     */
    fun withPinned(pinned: Boolean): HerdrSpace {
        val existing = raw[SPACES_PLUS_KEY] as? JsonObject ?: JsonObject(emptyMap())
        val spacesPlus = LinkedHashMap(existing)
        spacesPlus[SPACES_PLUS_PINNED_KEY] = JsonPrimitive(pinned)
        if (this.pinned != pinned) spacesPlus.remove(SPACES_PLUS_LOCKED_FOLDER_KEY)
        return HerdrSpace(JsonObject(raw + (SPACES_PLUS_KEY to JsonObject(spacesPlus))))
    }

    /**
     * The record the rest of the app reads, with the array position as its manual order. Its `folder` is the effective
     * location: [lockedFolder] when there is one, else the raw `folder`; [SpaceRecord.folderLocked] says which.
     *
     * @param order the space's index in the document's `spaces` array.
     * @return the record, or `null` when the object has no usable id.
     */
    fun toSpaceRecord(order: Int): SpaceRecord? {
        val id = id ?: return null
        val locked = lockedFolder
        return SpaceRecord(
            id = id,
            name = name,
            folder = locked ?: folder,
            pinned = pinned,
            order = order,
            folderLocked = locked != null,
        )
    }
}

/**
 * The desktop's `herdr-app` document: `{ "spaces": [ … ] }`, the single source of truth for spaces.
 *
 * Top-level JSON carries only `spaces` (the desktop `Document` has no `rest` field). Each space is kept raw so writes preserve
 * everything this app does not edit. The list order IS the manual order; [toSpacesDocument] gives each record its array index
 * as `order`.
 *
 * @property spaces the raw space objects, in document order.
 */
data class HerdrDocument(val spaces: List<JsonObject> = emptyList()) {
    /** The document as `doc.set` writes it: only a `spaces` array, never any other top-level key. */
    fun toJson(): JsonObject = JsonObject(mapOf("spaces" to JsonArray(spaces)))

    /** The records this document holds, in array order, skipping elements without a usable id. */
    fun toSpacesDocument(): SpacesDocument = SpacesDocument(
        spaces = spaces.mapIndexedNotNull { index, raw -> HerdrSpace(raw).toSpaceRecord(index) },
    )

    /**
     * Appends a new space in the shape the desktop accepts: `id`, `name`, `folder` and an empty `tabs` array.
     *
     * @param id the new space id.
     * @param name the display name.
     * @param folder the folder.
     * @return the document with the space appended.
     */
    fun appendSpace(id: String, name: String, folder: String): HerdrDocument = copy(
        spaces = spaces + JsonObject(
            linkedMapOf(
                "id" to JsonPrimitive(id),
                "name" to JsonPrimitive(name),
                "folder" to JsonPrimitive(folder),
                "tabs" to JsonArray(emptyList()),
            ),
        ),
    )

    /**
     * Applies [transform] to every space object whose id is [id]; every other space stays byte-for-byte its raw object.
     *
     * @param id the space id.
     * @param transform the change to that space's raw object.
     * @return the document with that space changed.
     */
    fun mapSpace(id: String, transform: (JsonObject) -> JsonObject): HerdrDocument = copy(
        spaces = spaces.map { raw -> if (HerdrSpace(raw).id == id) transform(raw) else raw },
    )

    /**
     * Replaces the `name` of the tab whose `id` is [tabId] with [name], keeping every other space, tab, `root` and unknown
     * field exactly as it was. Every field of the matching tab other than `name` is preserved. When no tab has that id the
     * document is returned unchanged.
     *
     * @param tabId the tab to rename.
     * @param name the new tab name.
     * @return the document with that tab renamed, or this document when the tab is absent.
     */
    fun withTabName(tabId: String, name: String): HerdrDocument {
        var changed = false
        val updated = spaces.map { space ->
            if (changed) return@map space
            val tabs = space["tabs"] as? JsonArray ?: return@map space
            var tabChanged = false
            val updatedTabs = tabs.map { element ->
                val tab = element as? JsonObject
                if (!tabChanged && tab != null && tab.string("id") == tabId) {
                    tabChanged = true
                    changed = true
                    JsonObject(tab + ("name" to JsonPrimitive(name)))
                } else {
                    element
                }
            }
            if (tabChanged) JsonObject(space + ("tabs" to JsonArray(updatedTabs))) else space
        }
        return if (changed) copy(spaces = updated) else this
    }

    /**
     * Removes every space object whose id is [id].
     *
     * @param id the space id.
     * @return the document without that space.
     */
    fun without(id: String): HerdrDocument = copy(spaces = spaces.filterNot { HerdrSpace(it).id == id })

    /**
     * Whether the document holds a space with this id.
     *
     * @param id the space id.
     * @return `true` when it does.
     */
    fun hasSpace(id: String): Boolean = spaces.any { HerdrSpace(it).id == id }

    /**
     * Moves a space one place earlier or later within its pinned group by swapping its raw object with its neighbour's
     * array slot. The display order is pinned spaces first, then array order, matching [sortSpaces]; swapping the slots of
     * two adjacent entries of the same group exchanges them without disturbing any other space's order. Moving past the
     * group boundary or either end leaves the document unchanged.
     *
     * @param id the space to move.
     * @param up `true` to move it earlier, `false` for later.
     * @return the document with the array reordered.
     */
    fun moved(id: String, up: Boolean): HerdrDocument {
        val indexed = spaces.mapIndexedNotNull { index, raw ->
            val space = HerdrSpace(raw)
            val spaceId = space.id ?: return@mapIndexedNotNull null
            IndexedHerdrSpace(index, spaceId, space.pinned, raw)
        }
        val sorted = indexed.sortedWith(compareBy<IndexedHerdrSpace> { !it.pinned }.thenBy { it.index })
        val position = sorted.indexOfFirst { it.id == id }
        if (position < 0) return this
        val neighbourPosition = if (up) position - 1 else position + 1
        if (neighbourPosition !in sorted.indices) return this
        val moving = sorted[position]
        val neighbour = sorted[neighbourPosition]
        if (moving.pinned != neighbour.pinned) return this
        val reordered = spaces.toMutableList()
        reordered[moving.index] = neighbour.raw
        reordered[neighbour.index] = moving.raw
        return copy(spaces = reordered)
    }

    private data class IndexedHerdrSpace(
        val index: Int,
        val id: String,
        val pinned: Boolean,
        val raw: JsonObject,
    )

    companion object {
        /**
         * Reads a `doc.get` value of [HERDR_DOCUMENT]. A missing, `null`, non-object, or `spaces`-less document yields the
         * empty document; a non-object element inside `spaces` is skipped. Nothing here throws: the document belongs to the
         * desktop and its shape is not this app's to enforce.
         *
         * @param value the `value` of `doc.get`, or `null`.
         * @return the raw document.
         */
        fun fromJson(value: JsonElement?): HerdrDocument {
            if (value == null || value is JsonNull) return HerdrDocument()
            val root = value as? JsonObject ?: return HerdrDocument()
            val array = root["spaces"] as? JsonArray ?: return HerdrDocument()
            return HerdrDocument(array.mapNotNull { it as? JsonObject })
        }
    }
}

/** Whether a raw space object is pinned via `spaces-plus.pinned == true`. */
internal fun isPinned(space: JsonObject): Boolean =
    ((space[SPACES_PLUS_KEY] as? JsonObject)?.get(SPACES_PLUS_PINNED_KEY) as? JsonPrimitive)?.booleanOrNull == true

/** A string member of an object; a number, boolean, object or array is not text and reads as absent. */
private fun JsonObject.string(key: String): String? =
    (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content
