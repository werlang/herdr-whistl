package io.github.werlang.whistl.data

import io.github.werlang.whistl.domain.Rejection
import io.github.werlang.whistl.support.RepoStack
import io.github.werlang.whistl.support.desktopDocJson
import io.github.werlang.whistl.support.desktopSpaceJson
import io.github.werlang.whistl.support.desktopTabJson
import io.github.werlang.whistl.support.spaceJson
import io.github.werlang.whistl.support.spacesDocJson
import io.github.werlang.whistl.support.terminalJson
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [DefaultSpacesRepository] on virtual time, against the in-memory core ([RepoStack.core]): `herdr-app` is the single
 * source of truth, every write preserves raw space objects, and the legacy `whistl` document migrates once.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SpacesRepositoryTest {

    /** A stack whose machine is connected with [desktop] stored in `herdr-app`. */
    private suspend fun TestScope.connectedWith(desktop: JsonObject?): Pair<RepoStack, String> {
        val h = RepoStack(this)
        h.core.desktop = desktop
        val id = h.addMachine()
        runCurrent()
        return h to id
    }

    private fun RepoStack.storedSpaces(): List<JsonObject> =
        core.desktop?.get("spaces")?.jsonArray?.map { it.jsonObject }.orEmpty()

    private fun herdrSpace(
        id: String,
        name: String,
        folder: String,
        pinned: Boolean = false,
        tabs: List<JsonObject> = emptyList(),
        spacesPlus: Map<String, JsonElement>? = null,
        extra: Map<String, JsonElement> = emptyMap(),
    ): JsonObject {
        val fields = LinkedHashMap<String, JsonElement>(extra)
        fields["id"] = JsonPrimitive(id)
        fields["name"] = JsonPrimitive(name)
        fields["folder"] = JsonPrimitive(folder)
        fields["tabs"] = JsonArray(tabs)
        val plus = LinkedHashMap<String, JsonElement>()
        spacesPlus?.let { plus.putAll(it) }
        if (pinned) plus["pinned"] = JsonPrimitive(true)
        if (plus.isNotEmpty()) fields["spaces-plus"] = JsonObject(plus)
        return JsonObject(fields)
    }

    private fun herdrDoc(vararg spaces: JsonObject): JsonObject = desktopDocJson(spaces.toList())

    private fun withTabsRoot(id: String, name: String, rootValue: String = "root-$id"): JsonObject =
        desktopTabJson(id, name).let { base ->
            JsonObject(
                base + mapOf(
                    "root" to JsonObject(mapOf("id" to JsonPrimitive(rootValue), "type" to JsonPrimitive("row"))),
                    "tab_unknown" to JsonPrimitive("keep-tab-$id"),
                ),
            )
        }

    /** Groups come out pinned first, then in array order. */
    @Test
    fun groupsAreOrderedPinnedFirstThenByArrayOrder() = runTest {
        val (h, _) = connectedWith(
            herdrDoc(
                herdrSpace("sp_a", "a", "/a"),
                herdrSpace("sp_c", "c", "/c"),
                herdrSpace("sp_b", "b", "/b", pinned = true),
                herdrSpace("sp_e", "e", "/e"),
                herdrSpace("sp_d", "d", "/d", pinned = true),
            ),
        )

        val group = h.spaces.groups().value.single()

        assertEquals(listOf("sp_b", "sp_d", "sp_a", "sp_c", "sp_e"), group.spaces.map { it.id })
        assertEquals(listOf(2, 4, 0, 1, 3), group.spaces.map { it.order })
        assertFalse(group.offline)
    }

    /** When the machine drops, its spaces stay on screen from the cache, flagged offline. */
    @Test
    fun anOfflineMachineRendersFromTheCacheWithTheOfflineFlag() = runTest {
        val (h, id) = connectedWith(herdrDoc(herdrSpace("sp_a", "a", "/a")))
        assertFalse(h.spaces.groups().value.single().offline)

        h.connector.lastSession!!.kill()
        runCurrent()

        val group = h.spaces.groups().value.single()
        assertTrue(group.offline)
        assertEquals(listOf("sp_a"), group.spaces.map { it.id })
        assertEquals("sp_a", h.cache.get(id)!!.spaces.single().id)
    }

    /** create appends the desktop's minimal shape: only id, name, folder and tabs: [], with no other top-level keys. */
    @Test
    fun createWritesANewSpaceWithDefaults() = runTest {
        val (h, id) = connectedWith(null)

        val result = h.spaces.create(id, folder = "~/code/web-app")

        val spaceId = (result as SpaceResult.Done).spaceId
        assertTrue(Regex("sp_[0-9a-f]{16}").matches(spaceId))
        val document = h.core.desktop!!
        assertEquals(setOf("spaces"), document.keys)
        val written = h.storedSpaces().single()
        assertEquals(setOf("id", "name", "folder", "tabs"), written.keys)
        assertEquals(spaceId, written.getValue("id").jsonPrimitive.content)
        assertEquals("web-app", written.getValue("name").jsonPrimitive.content)
        assertEquals("~/code/web-app", written.getValue("folder").jsonPrimitive.content)
        assertEquals(JsonArray(emptyList()), written.getValue("tabs"))
        assertNull("no pin field is written for a new unpinned space", written["spaces-plus"])
    }

    /**
     * R4 (phase 7 P2): a space stays under its machine after the machine is edited. Spaces are keyed by machine id, and an
     * edit keeps the id, so the same space is listed under the same machine after a rename and after a user change.
     */
    @Test
    fun spacesStayUnderTheSameMachineAfterAnEdit() = runTest {
        val (h, id) = connectedWith(null)
        val spaceId = (h.spaces.create(id, folder = "~/code/web-app") as SpaceResult.Done).spaceId
        runCurrent()

        h.machines.edit(id, NewMachine("renamed", "mac.local", 22, "root"), AuthMethod.Key)
        runCurrent()
        h.machines.edit(id, NewMachine("renamed", "mac.local", 22, "admin"), AuthMethod.Key)
        runCurrent()

        assertEquals(listOf(id), h.machines.machines().value.map { it.id })
        val group = h.spaces.groups().value.single()
        assertEquals(id, group.machineId)
        assertEquals(listOf(spaceId), group.spaces.map { it.id })
    }

    /** create with no folder uses `~`, and the default name is `~`. */
    @Test
    fun createDefaultsToTheHomeFolder() = runTest {
        val (h, id) = connectedWith(null)

        h.spaces.create(id)

        val written = h.storedSpaces().single()
        assertEquals("~", written.getValue("folder").jsonPrimitive.content)
        assertEquals("~", written.getValue("name").jsonPrimitive.content)
    }

    /** A folder with a NUL byte is rejected with its typed reason, and nothing is written. */
    @Test
    fun createRejectsABadFolderWithItsTypedReason() = runTest {
        val (h, id) = connectedWith(null)

        val result = h.spaces.create(id, folder = "a\u0000b")

        assertEquals(SpaceResult.Rejected(SpaceField.Folder, Rejection.NUL_OR_LINE_BREAK), result)
        assertNull(h.core.desktop)
    }

    /** A name longer than 64 characters is rejected with its typed reason. */
    @Test
    fun createRejectsALongNameWithItsTypedReason() = runTest {
        val (h, id) = connectedWith(null)

        val result = h.spaces.create(id, folder = "/tmp", name = "a".repeat(65))

        assertEquals(SpaceResult.Rejected(SpaceField.Name, Rejection.TOO_LONG), result)
    }

    /**
     * Every write to herdr-app preserves tabs, per-tab root and unknown tab fields, unknown space fields on both the mutated
     * and untouched spaces, unknown keys inside spaces-plus, and writes no extra top-level key.
     */
    @Test
    fun writesPreserveTabsRootUnknownFieldsAndWriteOnlySpacesAtTopLevel() = runTest {
        val mutatedTab = withTabsRoot("tb1", "Claude Code")
        val untouchedTab = withTabsRoot("tb2", "Deploy")
        val mutatedOriginal = herdrSpace(
            "sp_a",
            "a",
            "/a",
            tabs = listOf(mutatedTab),
            spacesPlus = mapOf("pinned" to JsonPrimitive(false), "mod_keep" to JsonPrimitive("yes")),
            extra = mapOf("x_owner" to JsonPrimitive("someone"), "nested" to JsonObject(mapOf("n" to JsonPrimitive(1)))),
        )
        val untouchedOriginal = herdrSpace(
            "sp_b",
            "b",
            "/b",
            tabs = listOf(untouchedTab),
            extra = mapOf("future_space" to JsonArray(listOf(JsonPrimitive("keep")))),
        )
        val (h, id) = connectedWith(herdrDoc(mutatedOriginal, untouchedOriginal))

        assertEquals(SpaceResult.Done("sp_a"), h.spaces.rename(id, "sp_a", "alpha"))
        assertEquals(SpaceResult.Done("sp_a"), h.spaces.moveDown(id, "sp_a"))
        assertEquals(SpaceResult.Done("sp_a"), h.spaces.setPinned(id, "sp_a", true))

        val document = h.core.desktop!!
        assertEquals("no extra top-level keys", setOf("spaces"), document.keys)
        val byId = h.storedSpaces().associateBy { it.getValue("id").jsonPrimitive.content }
        val mutated = byId.getValue("sp_a")
        assertEquals(untouchedOriginal, byId.getValue("sp_b"))
        assertEquals("alpha", mutated.getValue("name").jsonPrimitive.content)
        assertEquals(mutatedTab, mutated.getValue("tabs").jsonArray.single().jsonObject)
        assertEquals(JsonPrimitive("someone"), mutated.getValue("x_owner"))
        assertEquals(JsonPrimitive(1), mutated.getValue("nested").jsonObject.getValue("n"))
        assertEquals(
            JsonObject(
                mapOf(
                    "pinned" to JsonPrimitive(true),
                    "mod_keep" to JsonPrimitive("yes"),
                ),
            ),
            mutated.getValue("spaces-plus"),
        )
        assertEquals(listOf("sp_b", "sp_a"), h.storedSpaces().map { it.getValue("id").jsonPrimitive.content })
    }

    /**
     * Closing a space in Whistl kills its live matching agents, removes it from herdr-app permanently, and it does not come
     * back on a later refresh.
     */
    @Test
    fun closeKillsTheLiveMatchingAgentsThenRemovesTheSpacePermanently() = runTest {
        val (h, id) = connectedWith(
            herdrDoc(
                herdrSpace("sp_a", "web", "/home/u/web"),
                herdrSpace("sp_b", "api", "/home/u/api"),
            ),
        )
        h.core.terminals += terminalJson("t-cwd", cwd = "/home/u/web")
        h.core.terminals += terminalJson("t-label", cwd = "/tmp", labels = mapOf("whistl.space" to "sp_a"))
        h.core.terminals += terminalJson("t-other", cwd = "/home/u/api")
        h.core.terminals += terminalJson("t-finished", state = "finished", cwd = "/home/u/web")

        val result = h.spaces.close(id, "sp_a")

        assertEquals(SpaceResult.Done("sp_a"), result)
        assertEquals(listOf("t-cwd", "t-label"), h.core.killed)
        assertEquals(listOf("sp_b"), h.storedSpaces().map { it.getValue("id").jsonPrimitive.content })

        h.docChanges.notifyChanged(id)
        runCurrent()
        assertEquals("closed space does not come back on refresh", listOf("sp_b"), h.storedSpaces().map { it.getValue("id").jsonPrimitive.content })
        assertEquals(listOf("sp_b"), h.spaces.groups().value.single().spaces.map { it.id })
    }

    /** Close removes a space reached through the desktop tab map and kills its live agent. */
    @Test
    fun closeKillsAnAgentThatReachesTheSpaceThroughItsDesktopTab() = runTest {
        val (h, id) = connectedWith(
            herdrDoc(
                herdrSpace("sp_a", "web", "/home/u/web", tabs = listOf(desktopTabJson("tb1", "Claude"))),
                herdrSpace("sp_b", "api", "/home/u/api"),
            ),
        )
        h.core.terminals += terminalJson(
            "t-tab",
            cwd = "/tmp",
            labels = mapOf("herdr.tab" to "tb1", "herdr.space" to "sp_unknown"),
        )

        val result = h.spaces.close(id, "sp_a")

        assertEquals(SpaceResult.Done("sp_a"), result)
        assertEquals(listOf("t-tab"), h.core.killed)
        assertEquals(listOf("sp_b"), h.storedSpaces().map { it.getValue("id").jsonPrimitive.content })
    }

    /** Pin round-trips through spaces-plus.pinned and keeps other keys inside spaces-plus. */
    @Test
    fun pinRoundTripsThroughSpacesPlusAndKeepsItsOtherKeys() = runTest {
        val original = herdrSpace(
            "sp_a",
            "a",
            "/a",
            spacesPlus = mapOf("pinned" to JsonPrimitive(true), "mod_extra" to JsonPrimitive("keep")),
        )
        val (h, id) = connectedWith(herdrDoc(original))
        assertTrue(h.spaces.groups().value.single().spaces.single().pinned)

        assertEquals(SpaceResult.Done("sp_a"), h.spaces.setPinned(id, "sp_a", false))
        var stored = h.storedSpaces().single()
        assertEquals(
            JsonObject(mapOf("pinned" to JsonPrimitive(false), "mod_extra" to JsonPrimitive("keep"))),
            stored.getValue("spaces-plus"),
        )
        assertFalse(h.spaces.groups().value.single().spaces.single().pinned)

        assertEquals(SpaceResult.Done("sp_a"), h.spaces.setPinned(id, "sp_a", true))
        stored = h.storedSpaces().single()
        assertEquals(
            JsonObject(mapOf("pinned" to JsonPrimitive(true), "mod_extra" to JsonPrimitive("keep"))),
            stored.getValue("spaces-plus"),
        )
        assertTrue(h.spaces.groups().value.single().spaces.single().pinned)
    }

    /** Pinning a space without spaces-plus creates it; absent or false reads as unpinned. */
    @Test
    fun pinCreatesSpacesPlusWhenAbsentAndUnpinnedWhenFalse() = runTest {
        val (h, id) = connectedWith(
            herdrDoc(
                herdrSpace("sp_a", "a", "/a"),
                herdrSpace("sp_b", "b", "/b", spacesPlus = mapOf("pinned" to JsonPrimitive(false))),
            ),
        )
        assertEquals(listOf(false, false), h.spaces.groups().value.single().spaces.map { it.pinned })

        assertEquals(SpaceResult.Done("sp_a"), h.spaces.setPinned(id, "sp_a", true))
        val stored = h.storedSpaces().associateBy { it.getValue("id").jsonPrimitive.content }
        assertEquals(JsonObject(mapOf("pinned" to JsonPrimitive(true))), stored.getValue("sp_a").getValue("spaces-plus"))
        assertEquals(JsonObject(mapOf("pinned" to JsonPrimitive(false))), stored.getValue("sp_b").getValue("spaces-plus"))
    }

    /**
     * Unpinning removes `spaces-plus.locked_folder` in the same write while keeping unknown keys inside `spaces-plus`,
     * `tabs` and the raw `folder`; pinning again does not bring the old lock back and never rewrites `folder`.
     */
    @Test
    fun unpinDropsLockedFolderAndKeepsUnknownKeysTabsAndRawFolder() = runTest {
        val staleFolder = "/Users/me"
        val lockedFolder = "/Users/me/workspaces/team/web-app"
        val tab = withTabsRoot("tb1", "Claude Code")
        val original = herdrSpace(
            "sp_a",
            "web-app",
            staleFolder,
            pinned = true,
            tabs = listOf(tab),
            spacesPlus = mapOf(
                "locked_folder" to JsonPrimitive(lockedFolder),
                "mod_extra" to JsonPrimitive("keep"),
            ),
            extra = mapOf("unknown_space" to JsonPrimitive("keep")),
        )
        val (h, id) = connectedWith(herdrDoc(original))
        val before = h.spaces.groups().value.single().spaces.single()
        assertEquals(lockedFolder, before.folder)
        assertTrue(before.folderLocked)

        assertEquals(SpaceResult.Done("sp_a"), h.spaces.setPinned(id, "sp_a", false))

        var stored = h.storedSpaces().single()
        assertEquals(
            JsonObject(mapOf("pinned" to JsonPrimitive(false), "mod_extra" to JsonPrimitive("keep"))),
            stored.getValue("spaces-plus"),
        )
        assertEquals(staleFolder, stored.getValue("folder").jsonPrimitive.content)
        assertEquals(original.getValue("tabs"), stored.getValue("tabs"))
        assertEquals(JsonPrimitive("keep"), stored.getValue("unknown_space"))
        var space = h.spaces.groups().value.single().spaces.single()
        assertFalse(space.pinned)
        assertEquals(staleFolder, space.folder)
        assertFalse(space.folderLocked)

        assertEquals(SpaceResult.Done("sp_a"), h.spaces.setPinned(id, "sp_a", true))

        stored = h.storedSpaces().single()
        assertEquals(
            JsonObject(mapOf("pinned" to JsonPrimitive(true), "mod_extra" to JsonPrimitive("keep"))),
            stored.getValue("spaces-plus"),
        )
        assertEquals("a lock from an earlier pin never comes back", staleFolder, stored.getValue("folder").jsonPrimitive.content)
        assertEquals(original.getValue("tabs"), stored.getValue("tabs"))
        space = h.spaces.groups().value.single().spaces.single()
        assertTrue(space.pinned)
        assertEquals(staleFolder, space.folder)
        assertFalse(space.folderLocked)
    }

    /** Pinning an already pinned space leaves its locked folder and the other `spaces-plus` keys untouched. */
    @Test
    fun pinningAnAlreadyPinnedSpaceLeavesItsLockedFolder() = runTest {
        val staleFolder = "/Users/me"
        val lockedFolder = "/Users/me/workspaces/team/web-app"
        val spacesPlus = mapOf(
            "locked_folder" to JsonPrimitive(lockedFolder),
            "mod_extra" to JsonPrimitive("keep"),
        )
        val original = herdrSpace(
            "sp_a",
            "web-app",
            staleFolder,
            pinned = true,
            spacesPlus = spacesPlus,
        )
        val (h, id) = connectedWith(herdrDoc(original))

        assertEquals(SpaceResult.Done("sp_a"), h.spaces.setPinned(id, "sp_a", true))

        val stored = h.storedSpaces().single()
        assertEquals(JsonObject(spacesPlus + ("pinned" to JsonPrimitive(true))), stored.getValue("spaces-plus"))
        assertEquals(staleFolder, stored.getValue("folder").jsonPrimitive.content)
        val space = h.spaces.groups().value.single().spaces.single()
        assertEquals(lockedFolder, space.folder)
        assertTrue(space.folderLocked)
    }

    /** Rename and move keep `locked_folder`, `tabs` and the raw `folder`; the effective folder stays the locked one. */
    @Test
    fun renameAndMoveKeepLockedFolderAndRawFolder() = runTest {
        val staleFolder = "/Users/me"
        val lockedFolder = "/Users/me/workspaces/team/web-app"
        val tab = withTabsRoot("tb1", "Claude Code")
        val first = herdrSpace(
            "sp_a",
            "web-app",
            staleFolder,
            pinned = true,
            tabs = listOf(tab),
            spacesPlus = mapOf(
                "locked_folder" to JsonPrimitive(lockedFolder),
                "mod_extra" to JsonPrimitive("keep"),
            ),
        )
        val second = herdrSpace("sp_b", "other", "/srv/other", pinned = true)
        val (h, id) = connectedWith(herdrDoc(first, second))

        assertEquals(SpaceResult.Done("sp_a"), h.spaces.rename(id, "sp_a", "web-app-renamed"))
        assertEquals(SpaceResult.Done("sp_a"), h.spaces.moveDown(id, "sp_a"))

        val stored = h.storedSpaces().associateBy { it.getValue("id").jsonPrimitive.content }
        assertEquals(listOf("sp_b", "sp_a"), h.storedSpaces().map { it.getValue("id").jsonPrimitive.content })
        val moved = stored.getValue("sp_a")
        assertEquals("web-app-renamed", moved.getValue("name").jsonPrimitive.content)
        assertEquals(staleFolder, moved.getValue("folder").jsonPrimitive.content)
        assertEquals(first.getValue("tabs"), moved.getValue("tabs"))
        assertEquals(
            JsonObject(
                mapOf(
                    "pinned" to JsonPrimitive(true),
                    "locked_folder" to JsonPrimitive(lockedFolder),
                    "mod_extra" to JsonPrimitive("keep"),
                ),
            ),
            moved.getValue("spaces-plus"),
        )
        assertEquals(second, stored.getValue("sp_b"))
        val space = h.spaces.groups().value.single().spaces.first { it.id == "sp_a" }
        assertEquals(lockedFolder, space.folder)
        assertTrue(space.folderLocked)
    }

    /** Move reorders the spaces array inside the pinned group; at the group or list edge nothing changes. */
    @Test
    fun moveReordersTheArrayWithinThePinnedGroup() = runTest {
        val (h, id) = connectedWith(
            herdrDoc(
                herdrSpace("sp_p1", "p1", "/p1", pinned = true),
                herdrSpace("sp_p2", "p2", "/p2", pinned = true),
                herdrSpace("sp_u1", "u1", "/u1"),
                herdrSpace("sp_u2", "u2", "/u2"),
            ),
        )

        assertEquals(SpaceResult.Done("sp_p1"), h.spaces.moveDown(id, "sp_p1"))
        assertEquals(listOf("sp_p2", "sp_p1", "sp_u1", "sp_u2"), h.storedSpaces().map { it.getValue("id").jsonPrimitive.content })
        assertEquals(listOf("sp_p2", "sp_p1", "sp_u1", "sp_u2"), h.spaces.groups().value.single().spaces.map { it.id })

        assertEquals(SpaceResult.Done("sp_u1"), h.spaces.moveUp(id, "sp_u1"))
        assertEquals("cannot cross into the pinned group", listOf("sp_p2", "sp_p1", "sp_u1", "sp_u2"), h.storedSpaces().map { it.getValue("id").jsonPrimitive.content })
        assertEquals("at top of pinned group", SpaceResult.Done("sp_p2"), h.spaces.moveUp(id, "sp_p2"))
        assertEquals("lasting", listOf("sp_p2", "sp_p1", "sp_u1", "sp_u2"), h.storedSpaces().map { it.getValue("id").jsonPrimitive.content })
        assertEquals("last cannot move down", SpaceResult.Done("sp_u2"), h.spaces.moveDown(id, "sp_u2"))
        assertEquals(listOf("sp_p2", "sp_p1", "sp_u1", "sp_u2"), h.storedSpaces().map { it.getValue("id").jsonPrimitive.content })
        assertEquals(listOf(0, 1, 2, 3), h.spaces.groups().value.single().spaces.sortedBy { it.order }.map { it.order })
    }

    /** Two spaces sharing one folder stay distinct; identity is the id and closing one leaves the other. */
    @Test
    fun duplicateFoldersKeepBothSpacesAndOperationsUseTheId() = runTest {
        val (h, id) = connectedWith(
            herdrDoc(
                herdrSpace("sp_one", "one", "/p/shared", tabs = listOf(desktopTabJson("tb1"))),
                herdrSpace("sp_two", "two", "/p/shared", tabs = listOf(desktopTabJson("tb2"))),
            ),
        )
        val group = h.spaces.groups().value.single()
        assertEquals(listOf("sp_one", "sp_two"), group.spaces.map { it.id })
        assertEquals(listOf("/p/shared", "/p/shared"), group.spaces.map { it.folder })
        assertEquals(mapOf("tb1" to "sp_one", "tb2" to "sp_two"), group.tabSpaces)

        assertEquals(SpaceResult.Done("sp_one"), h.spaces.rename(id, "sp_one", "renamed"))
        assertEquals(SpaceResult.Done("sp_two"), h.spaces.close(id, "sp_two"))
        val left = h.storedSpaces().single()
        assertEquals("sp_one", left.getValue("id").jsonPrimitive.content)
        assertEquals("renamed", left.getValue("name").jsonPrimitive.content)
        assertEquals("/p/shared", left.getValue("folder").jsonPrimitive.content)
    }

    /**
     * Unnamed spaces follow the desktop's naming rule: defaultSpaceName of a non-blank folder, falling back to the id only
     * when both name and folder are blank. The rpi5 shape with blank folders and names keeps its stored names.
     */
    @Test
    fun unnamedSpacesTakeTheFolderNameOrTheIdWhenFolderIsBlankToo() = runTest {
        val (h, _) = connectedWith(
            herdrDoc(
                herdrSpace("sp1", "", "~/code/web-app"),
                herdrSpace("sp2", "", "~"),
                herdrSpace("sp3", "", "/"),
                herdrSpace("sp4", "", ""),
                JsonObject(
                    mapOf(
                        "id" to JsonPrimitive("sp5"),
                        "folder" to JsonPrimitive(""),
                        "tabs" to JsonArray(emptyList()),
                    ),
                ),
            ),
        )

        val byId = h.spaces.groups().value.single().spaces.associateBy { it.id }
        assertEquals("web-app", byId.getValue("sp1").name)
        assertEquals("~", byId.getValue("sp2").name)
        assertEquals("/", byId.getValue("sp3").name)
        assertEquals("sp4", byId.getValue("sp4").name)
        assertEquals("sp5", byId.getValue("sp5").name)
    }

    /** A desktop document that cannot be read keeps the last tab map and names. */
    @Test
    fun anUnavailableDesktopDocumentKeepsTheLastTabNames() = runTest {
        val (h, id) = connectedWith(
            herdrDoc(
                herdrSpace("sp9aed68", "gladcode2", "/root", tabs = listOf(desktopTabJson("tb1", "Claude Code"))),
            ),
        )
        assertEquals(mapOf("tb1" to "Claude Code"), h.spaces.groups().value.single().tabNames)

        h.core.desktopReadFails = true
        h.docChanges.notifyChanged(id)
        runCurrent()

        val group = h.spaces.groups().value.single()
        assertEquals(mapOf("tb1" to "sp9aed68"), group.tabSpaces)
        assertEquals(mapOf("tb1" to "Claude Code"), group.tabNames)
        assertEquals(listOf("gladcode2"), group.spaces.map { it.name })
    }

    /** An edit to a space that is not in the document is reported, not guessed. */
    @Test
    fun editingAnUnknownSpaceIsReported() = runTest {
        val (h, id) = connectedWith(herdrDoc(herdrSpace("sp_a", "a", "/a")))

        assertEquals(SpaceResult.UnknownSpace("sp_missing"), h.spaces.rename(id, "sp_missing", "x"))
        assertEquals(SpaceResult.UnknownSpace("sp_missing"), h.spaces.close(id, "sp_missing"))
    }

    /** A `doc` event for a connected machine makes the repository read herdr-app again. */
    @Test
    fun aDocumentChangeRereadsTheDocument() = runTest {
        val (h, id) = connectedWith(herdrDoc(herdrSpace("sp_a", "a", "/a")))
        h.core.desktop = herdrDoc(herdrSpace("sp_a", "a", "/a"), herdrSpace("sp_new", "new", "/new"))

        h.docChanges.notifyChanged(id)
        runCurrent()

        assertEquals(listOf("sp_a", "sp_new"), h.spaces.groups().value.single().spaces.map { it.id })
    }

    /** While the machine is not connected, a write is refused as MachineOffline and nothing is sent. */
    @Test
    fun aWriteWhileOfflineIsRefused() = runTest {
        val (h, id) = connectedWith(null)
        h.connector.lastSession!!.kill()
        runCurrent()

        assertEquals(SpaceResult.MachineOffline, h.spaces.create(id, folder = "/tmp"))
        assertNull(h.core.desktop)
    }

    /** A desktop document that changes name or folder is followed directly; Whistl's rename writes herdr-app. */
    @Test
    fun desktopChangesAreReflectedAndWhistlRenameWritesTheDocument() = runTest {
        val h = RepoStack(this)
        h.core.desktop = herdrDoc(herdrSpace("sp9aed68", "gladcode2", "/root"))
        val machineId = h.addMachine()
        runCurrent()
        assertEquals("gladcode2", h.spaces.groups().value.single().spaces.single().name)

        h.core.methods.clear()
        h.docChanges.notifyChanged(machineId)
        runCurrent()
        assertFalse("an unchanged document is not rewritten", h.core.methods.contains("doc.set"))

        h.core.desktop = herdrDoc(herdrSpace("sp9aed68", "gladcode2 production", "/root"))
        h.docChanges.notifyChanged(machineId)
        runCurrent()
        assertEquals("gladcode2 production", h.spaces.groups().value.single().spaces.single().name)

        assertEquals(SpaceResult.Done("sp9aed68"), h.spaces.rename(machineId, "sp9aed68", "mine"))
        runCurrent()
        assertEquals("mine", h.storedSpaces().single().getValue("name").jsonPrimitive.content)
        assertEquals("mine", h.spaces.groups().value.single().spaces.single().name)

        h.docChanges.notifyChanged(machineId)
        runCurrent()
        assertEquals("mine", h.spaces.groups().value.single().spaces.single().name)
    }

    /** A blank desktop folder is followed: no stale cwd match and no invented folder line. */
    @Test
    fun aDesktopFolderThatBecomesBlankIsFollowed() = runTest {
        val h = RepoStack(this)
        h.core.desktop = herdrDoc(herdrSpace("sp9aed68", "gladcode2", "/root"))
        val machineId = h.addMachine()
        runCurrent()
        assertEquals("/root", h.spaces.groups().value.single().spaces.single().folder)

        h.core.desktop = herdrDoc(herdrSpace("sp9aed68", "gladcode2", ""))
        h.docChanges.notifyChanged(machineId)
        runCurrent()

        val space = h.spaces.groups().value.single().spaces.single()
        assertEquals("", space.folder)
        assertEquals("gladcode2", space.name)
        assertEquals(false, space.pinned)
        assertEquals(0, space.order)
    }

    /**
     * One-time idempotent migration: legacy whistl spaces are imported into herdr-app by id with their `sp_...` ids,
     * duplicate folders, pinned state as spaces-plus, tabs: [], and the legacy doc is marked migrated without losing its old
     * spaces or unknown fields. Closing a migrated space never re-imports it, and later old Whistl writes are ignored.
     */
    @Test
    fun legacyWhistlSpacesMigrateOnceAndClosedOnesDoNotReappear() = runTest {
        val h = RepoStack(this)
        h.core.value = spacesDocJson(
            spaces = listOf(
                spaceJson("sp_dup1", "one", "/p/shared", order = 1, extra = mapOf("legacy_extra" to JsonPrimitive("x"))),
                spaceJson("sp_pin", "pinned", "/p/shared", pinned = true, order = 2),
                spaceJson("sp_dup2", "two", "/p/shared", order = 0),
            ),
            extra = mapOf("future_top" to JsonPrimitive("keep-me")),
        )
        val machineId = h.addMachine()
        runCurrent()

        val migratedDoc = h.core.desktop!!
        assertEquals(setOf("spaces"), migratedDoc.keys)
        val migrated = h.storedSpaces()
        assertEquals(listOf("sp_pin", "sp_dup2", "sp_dup1"), migrated.map { it.getValue("id").jsonPrimitive.content })
        assertEquals(listOf("/p/shared", "/p/shared", "/p/shared"), migrated.map { it.getValue("folder").jsonPrimitive.content })
        assertEquals(listOf("pinned", "two", "one"), migrated.map { it.getValue("name").jsonPrimitive.content })
        assertTrue(migrated.all { it.getValue("tabs") == JsonArray(emptyList()) })
        assertEquals(
            JsonObject(mapOf("pinned" to JsonPrimitive(true))),
            migrated.first().getValue("spaces-plus"),
        )
        assertNull("unpinned migrated spaces have no pin field", migrated[1]["spaces-plus"])

        val legacyAfter = h.core.value!!
        assertEquals(JsonPrimitive(true), legacyAfter.getValue("migratedToHerdrApp"))
        assertEquals(JsonPrimitive("keep-me"), legacyAfter.getValue("future_top"))
        assertEquals(3, legacyAfter.getValue("spaces").jsonArray.size)

        // Closing a migrated space removes it from herdr-app and it must not come back from stale legacy spaces.
        val closedId = "sp_dup2"
        assertEquals(SpaceResult.Done(closedId), h.spaces.close(machineId, closedId))
        h.docChanges.notifyChanged(machineId)
        runCurrent()
        assertTrue(h.storedSpaces().none { it.getValue("id").jsonPrimitive.content == closedId })

        // Old Whistl writes only the legacy document: new Whistl ignores them as authority.
        h.core.value = spacesDocJson(
            spaces = listOf(
                spaceJson("sp_dup1", "one", "/p/shared", order = 0),
                spaceJson("sp_new_old_client", "old-client", "/old", order = 1),
            ),
        )
        h.docChanges.notifyChanged(machineId)
        runCurrent()
        assertEquals(
            listOf("sp_pin", "sp_dup1"),
            h.storedSpaces().map { it.getValue("id").jsonPrimitive.content },
        )

        // Idempotent: another refresh writes nothing.
        h.core.methods.clear()
        h.docChanges.notifyChanged(machineId)
        runCurrent()
        assertFalse("no doc.set after migration is complete", h.core.methods.contains("doc.set"))
    }

    /** A migration updates only missing ids and keeps existing herdr-app spaces untouched. */
    @Test
    fun migrationAppendsOnlyMissingIdsAndPreservesExistingSpaces() = runTest {
        val existing = herdrSpace(
            "sp_a",
            "desktop-name",
            "/desktop",
            tabs = listOf(withTabsRoot("tb1", "Tab")),
            extra = mapOf("unknown_keep" to JsonPrimitive(true)),
        )
        val h = RepoStack(this)
        h.core.value = spacesDocJson(
            listOf(
                spaceJson("sp_a", "legacy-name", "/legacy", pinned = true, order = 0),
                spaceJson("sp_b", "legacy-b", "/legacy-b", order = 1),
            ),
        )
        h.core.desktop = herdrDoc(existing)
        val machineId = h.addMachine()
        runCurrent()

        val spaces = h.storedSpaces()
        assertEquals(listOf("sp_a", "sp_b"), spaces.map { it.getValue("id").jsonPrimitive.content })
        assertEquals(existing, spaces[0])
        assertNull(spaces[1]["spaces-plus"])
        assertEquals(setOf("spaces"), h.core.desktop!!.keys)
        assertEquals(JsonPrimitive(true), h.core.value!!.getValue("migratedToHerdrApp"))

        // No rewrite on a subsequent refresh.
        h.core.methods.clear()
        h.docChanges.notifyChanged(machineId)
        runCurrent()
        assertFalse(h.core.methods.contains("doc.set"))
    }

    /**
     * A compare-and-set conflict retry re-reads herdr-app: the concurrent writer's space, tabs, root and unknown fields all
     * survive, and the retried write keeps only the spaces top-level key.
     */
    @Test
    fun casConflictRetryKeepsTheConcurrentWritersSpaceAndRawFields() = runTest {
        val originalTab = withTabsRoot("tb1", "Original")
        val original = herdrSpace(
            "sp_a", "a", "/a",
            tabs = listOf(originalTab),
            extra = mapOf("x_owner" to JsonPrimitive("original")),
        )
        val concurrentSpace = herdrSpace(
            "sp_c", "concurrent", "/c",
            tabs = listOf(withTabsRoot("tb2", "Concurrent")),
            extra = mapOf("x_owner" to JsonPrimitive("other-app")),
        )
        val (h, id) = connectedWith(herdrDoc(original))
        var conflicted = false
        h.core.beforeSet = { core ->
            if (!conflicted) {
                conflicted = true
                core.desktop = herdrDoc(original, concurrentSpace)
                core.desktopVersion += 1
            }
        }

        val result = h.spaces.create(id, folder = "~/code/new-app")
        val newId = (result as SpaceResult.Done).spaceId

        assertTrue("the first write conflicted and retried", conflicted)
        val document = h.core.desktop!!
        assertEquals(setOf("spaces"), document.keys)
        val spaces = h.storedSpaces()
        assertEquals(listOf("sp_a", "sp_c", newId), spaces.map { it.getValue("id").jsonPrimitive.content })
        assertEquals(original, spaces[0])
        assertEquals(concurrentSpace, spaces[1])
        assertEquals("new-app", spaces[2].getValue("name").jsonPrimitive.content)
    }
}
