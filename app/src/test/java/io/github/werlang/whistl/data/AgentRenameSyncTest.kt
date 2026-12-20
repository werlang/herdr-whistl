package io.github.werlang.whistl.data

import io.github.werlang.whistl.core.rpc.TransportLost
import io.github.werlang.whistl.domain.Agent
import io.github.werlang.whistl.support.RepoStack
import io.github.werlang.whistl.support.desktopDocJson
import io.github.werlang.whistl.support.desktopSpaceJson
import io.github.werlang.whistl.support.desktopTabWithRootJson
import io.github.werlang.whistl.support.desktopTerminalBlock
import io.github.werlang.whistl.support.eventsSnapshot
import io.github.werlang.whistl.support.snapshotPipe
import io.github.werlang.whistl.support.terminalJson
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Renaming an agent syncs with the Herdr desktop's `herdr-app` tabs both ways (SPEC §1, §2.4): Whistl writes the tab's
 * `name` when the terminal belongs to a tab, clears a leftover `whistl.name`, and falls back to the label only when the
 * terminal is in no tab; a tab name set on the desktop wins on screen.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AgentRenameSyncTest {

    private suspend fun TestScope.connected(
        desktop: JsonObject?,
        terminals: List<JsonObject> = emptyList(),
    ): Pair<RepoStack, String> {
        val h = RepoStack(this)
        h.core.desktop = desktop
        h.connector.eventsPipeFactory = { snapshotPipe(eventsSnapshot(1, terminals)) }
        val id = h.addMachine()
        runCurrent()
        return h to id
    }

    private fun tab(
        id: String,
        name: String?,
        root: JsonObject,
        extra: Map<String, JsonElement> = emptyMap(),
    ): JsonObject = JsonObject(extra + desktopTabWithRootJson(id, name, root))

    private fun simpleDesktop(tabName: String? = "Old", tabId: String = "tb1", address: String = "t1"): JsonObject =
        desktopDocJson(
            listOf(
                desktopSpaceJson(
                    "sp1",
                    "Alpha",
                    "/a",
                    tabs = listOf(tab(tabId, tabName, desktopTerminalBlock("b1", address))),
                ),
            ),
        )

    private fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    private fun RepoStack.methodsNamed(name: String): List<String> =
        core.methods.filter { it == name }

    private fun RepoStack.requestsNamed(name: String): List<JsonObject> =
        core.requests.filter { it["method"]?.jsonPrimitive?.content == name }

    private fun JsonObject.env() = getValue("params").jsonObject

    private fun JsonObject.sentLabels(): JsonObject =
        env().getValue("labels").jsonObject

    /** A rename resolves the terminal's pane block in a tab root and changes only that tab's `name`, with the read version. */
    @Test
    fun aRenameInATabRootWritesOnlyThatTabsNameWithTheReadVersion() = runTest {
        val original = json(
            """
            {"spaces": [
              {
                "id": "sp1", "name": "Alpha", "folder": "/a",
                "spaces-plus": {"pinned": true, "mod_extra": "keep"},
                "unknown_space": {"nested": [1, 2, 3]},
                "tabs": [
                  {"id": "tb1", "name": "Old Tab", "root": {"id": "r1", "type": "row", "children": [
                    {"id": "c1", "type": "column", "children": [
                      {"id": "b1", "type": "block", "content": {"terminal": "t1"}},
                      {"id": "m1", "type": "block", "content": {"mod": "chat"}, "size": {"w": 1}}
                    ]},
                    {"id": "b2", "type": "block", "content": {"terminal": "t2"}}
                  ]}, "tab_extra": {"keep": true}},
                  {"id": "tb2", "name": "Second", "root": {"id": "b2", "type": "block", "content": {"terminal": "t2"}}, "tab_extra": "second"}
                ]
              },
              {
                "id": "sp2", "name": "Beta", "folder": "/b",
                "tabs": [{"id": "tb3", "name": "Third", "root": {"id": "b3", "type": "block", "content": {"terminal": "t3"}}}],
                "other": "untouched"
              }
            ]}
            """,
        )
        val terminal = terminalJson(
            "t1",
            labels = mapOf("herdr.space" to "sp1", "herdr.tab" to "tb3"),
        )
        val (h, id) = connected(original, listOf(terminal))
        h.core.methods.clear()
        h.core.requests.clear()

        assertEquals(ActionResult.Done, h.agents.act(id, "t1", AgentAction.Rename("  Deploy  ")))
        runCurrent()

        val expected = json(
            """
            {"spaces": [
              {
                "id": "sp1", "name": "Alpha", "folder": "/a",
                "spaces-plus": {"pinned": true, "mod_extra": "keep"},
                "unknown_space": {"nested": [1, 2, 3]},
                "tabs": [
                  {"id": "tb1", "name": "Deploy", "root": {"id": "r1", "type": "row", "children": [
                    {"id": "c1", "type": "column", "children": [
                      {"id": "b1", "type": "block", "content": {"terminal": "t1"}},
                      {"id": "m1", "type": "block", "content": {"mod": "chat"}, "size": {"w": 1}}
                    ]},
                    {"id": "b2", "type": "block", "content": {"terminal": "t2"}}
                  ]}, "tab_extra": {"keep": true}},
                  {"id": "tb2", "name": "Second", "root": {"id": "b2", "type": "block", "content": {"terminal": "t2"}}, "tab_extra": "second"}
                ]
              },
              {
                "id": "sp2", "name": "Beta", "folder": "/b",
                "tabs": [{"id": "tb3", "name": "Third", "root": {"id": "b3", "type": "block", "content": {"terminal": "t3"}}}],
                "other": "untouched"
              }
            ]}
            """,
        )
        assertEquals(expected, h.core.desktop)
        val set = h.requestsNamed("doc.set").single()
        assertEquals("herdr-app", set.env().getValue("name").jsonPrimitive.content)
        assertEquals("the read version is sent", 1L, set.env().getValue("version").jsonPrimitive.content.toLong())
        assertEquals(2L, h.core.desktopVersion)
        assertTrue("a pane-root rename never writes a label", h.methodsNamed("terminal.label").isEmpty())
        val agent = h.agents.agents.value.single()
        assertEquals("Deploy", agent.tabName)
        assertEquals("Deploy", agent.displayName)
    }

    /** Without a pane block in any root, a top-level terminal's `herdr.tab` names the existing tab to rename. */
    @Test
    fun aRenameResolvesTheTabFromTheHerdrTabLabelWhenTheAddressIsInNoRoot() = runTest {
        val original = desktopDocJson(
            listOf(
                desktopSpaceJson(
                    "sp1",
                    "Alpha",
                    "/a",
                    tabs = listOf(
                        tab("tb1", "First", desktopTerminalBlock("b1", "t-other")),
                        tab("tb2", "Second", desktopTerminalBlock("b2", "t-other-2")),
                    ),
                ),
            ),
        )
        val terminal = terminalJson("t1", labels = mapOf("herdr.space" to "sp1", "herdr.tab" to "tb2"))
        val (h, id) = connected(original, listOf(terminal))
        h.core.methods.clear()
        h.core.requests.clear()

        assertEquals(ActionResult.Done, h.agents.act(id, "t1", AgentAction.Rename("By label")))
        runCurrent()

        val expected = desktopDocJson(
            listOf(
                desktopSpaceJson(
                    "sp1",
                    "Alpha",
                    "/a",
                    tabs = listOf(
                        tab("tb1", "First", desktopTerminalBlock("b1", "t-other")),
                        tab("tb2", "By label", desktopTerminalBlock("b2", "t-other-2")),
                    ),
                ),
            ),
        )
        assertEquals(expected, h.core.desktop)
        assertEquals(1, h.methodsNamed("doc.set").size)
        assertTrue(h.methodsNamed("terminal.label").isEmpty())
        assertEquals("By label", h.agents.agents.value.single().displayName)
    }

    /** A sub-agent carries its parent's `herdr.tab`, but never renames that tab: it falls back to its own label. */
    @Test
    fun aSubAgentWithAHerdrTabLabelFallsBackToTheLabelAndLeavesTheTabAlone() = runTest {
        val desktop = simpleDesktop(tabName = "Parent Tab", tabId = "tb-parent", address = "t-parent")
        val labels = mapOf("herdr.space" to "sp1", "herdr.tab" to "tb-parent")
        val terminal = terminalJson("t-sub", labels = labels, parent = "t-parent")
        val (h, id) = connected(desktop, listOf(terminal))
        h.core.terminals += terminalJson("t-sub", labels = labels, parent = "t-parent")
        h.core.methods.clear()
        h.core.requests.clear()

        assertEquals(ActionResult.Done, h.agents.act(id, "t-sub", AgentAction.Rename("Sub name")))
        runCurrent()

        assertEquals(desktop, h.core.desktop)
        assertTrue("no doc.set for a sub-agent", h.methodsNamed("doc.set").isEmpty())
        val labelWrite = h.requestsNamed("terminal.label").single()
        assertEquals("Sub name", labelWrite.sentLabels().getValue("whistl.name").jsonPrimitive.content)
        val agent = h.agents.agents.value.single()
        assertNull(agent.tabName)
        assertEquals("Sub name", agent.displayName)
    }

    /** A tab renamed on the desktop shows here at once, over a leftover `whistl.name`, through a real refresh. */
    @Test
    fun aDesktopTabRenameShowsOverALeftoverWhistlLabel() = runTest {
        val terminal = terminalJson(
            "t1",
            labels = mapOf("herdr.space" to "sp1", "whistl.name" to "old"),
        )
        val (h, id) = connected(simpleDesktop(tabName = "Old Desk"), listOf(terminal))
        assertEquals(mapOf("t1" to "tb1"), h.spaces.groups().value.single().terminalTabs)
        assertEquals("Old Desk", h.agents.agents.value.single().displayName)

        h.core.desktop = simpleDesktop(tabName = "Desk")
        h.docChanges.notifyChanged(id)
        runCurrent()

        val agent = h.agents.agents.value.single()
        assertEquals("Desk", agent.tabName)
        assertEquals("Desk", agent.displayName)
    }

    /** A terminal in a tab the desktop adopted (`adopt:tb:<address>`, no `herdr.tab`) follows its tab name both ways. */
    @Test
    fun anAdoptedTabNameShowsAndFollowsTheDesktop() = runTest {
        val terminal = terminalJson(
            "t-adopt",
            labels = mapOf("herdr.space" to "sp1", "whistl.name" to "old"),
        )
        val (h, id) = connected(
            simpleDesktop(tabName = "Adopt Old", tabId = "adopt:tb:t-adopt", address = "t-adopt"),
            listOf(terminal),
        )
        assertEquals(mapOf("t-adopt" to "adopt:tb:t-adopt"), h.spaces.groups().value.single().terminalTabs)
        assertEquals("Adopt Old", h.agents.agents.value.single().displayName)

        h.core.desktop = simpleDesktop(tabName = "Adopt New", tabId = "adopt:tb:t-adopt", address = "t-adopt")
        h.docChanges.notifyChanged(id)
        runCurrent()

        val agent = h.agents.agents.value.single()
        assertEquals("Adopt New", agent.tabName)
        assertEquals("Adopt New", agent.displayName)
    }

    /** A blank desktop tab name falls back to `whistl.name`, then to `where`. */
    @Test
    fun aBlankTabNameFallsBackToTheLabelThenWhere() = runTest {
        val desktop = desktopDocJson(
            listOf(
                desktopSpaceJson(
                    "sp1",
                    "Alpha",
                    "/a",
                    tabs = listOf(
                        tab("tb1", "", desktopTerminalBlock("b1", "t1")),
                        tab("tb2", "", desktopTerminalBlock("b2", "t2")),
                    ),
                ),
            ),
        )
        val labeled = terminalJson(
            "t1",
            labels = mapOf("herdr.space" to "sp1", "whistl.name" to "From label"),
            where = "Alpha / From where",
        )
        val unlabeled = terminalJson(
            "t2",
            labels = mapOf("herdr.space" to "sp1"),
            where = "Alpha / From where",
        )
        val (h, _) = connected(desktop, listOf(labeled, unlabeled))
        assertEquals(mapOf("t1" to "tb1", "t2" to "tb2"), h.spaces.groups().value.single().terminalTabs)

        val byAddress = h.agents.agents.value.associateBy { it.agent.terminal.address }
        assertEquals("From label", byAddress.getValue("t1").displayName)
        assertEquals("From where", byAddress.getValue("t2").displayName)
    }

    /** One conflict re-reads the document and retries the write, then succeeds. */
    @Test
    fun aConflictRereadsTheDocumentAndThenSucceeds() = runTest {
        val terminal = terminalJson("t1", labels = mapOf("herdr.space" to "sp1"))
        val (h, id) = connected(simpleDesktop(tabName = "Old"), listOf(terminal))
        h.core.methods.clear()
        h.core.requests.clear()
        var injected = 0
        h.core.beforeSet = { core ->
            if (injected == 0) {
                injected++
                core.desktopVersion = core.desktopVersion + 1
            }
        }

        assertEquals(ActionResult.Done, h.agents.act(id, "t1", AgentAction.Rename("New")))

        assertEquals(simpleDesktop(tabName = "New"), h.core.desktop)
        assertEquals("two CAS attempts after one conflict", 2, h.methodsNamed("doc.set").size)
        assertEquals("initial check plus one read per attempt", 3, h.methodsNamed("doc.get").size)
        assertTrue(h.methodsNamed("terminal.label").isEmpty())
    }

    /** A conflict on every attempt fails the action after the allowed tries, with no label written. */
    @Test
    fun conflictsOnEveryAttemptFailWithoutWritingALabel() = runTest {
        val original = simpleDesktop(tabName = "Old")
        val terminal = terminalJson("t1", labels = mapOf("herdr.space" to "sp1"))
        val (h, id) = connected(original, listOf(terminal))
        h.core.methods.clear()
        h.core.requests.clear()
        h.core.beforeSet = { core -> core.desktopVersion = core.desktopVersion + 1 }

        assertEquals(ActionResult.Failed(AgentAction.Rename("New")), h.agents.act(id, "t1", AgentAction.Rename("New")))

        assertEquals(original, h.core.desktop)
        assertEquals(5, h.methodsNamed("doc.set").size)
        assertTrue("no label fallback after a conflict", h.methodsNamed("terminal.label").isEmpty())
    }

    /** With no live connection, renaming reports offline and sends no command. */
    @Test
    fun renameWithoutALiveClientIsOffline() = runTest {
        val terminal = terminalJson("t1", labels = mapOf("herdr.space" to "sp1"))
        val (h, id) = connected(simpleDesktop(), listOf(terminal))
        val remembered = h.agents.agents.value.single().agent.terminal
        h.connector.lastSession!!.kill()
        runCurrent()
        h.core.methods.clear()
        h.core.requests.clear()

        assertEquals(TabRename.Offline, h.spaces.renameAgentTab(id, remembered, "New"))
        assertEquals(ActionResult.Offline, h.agents.act(id, "t1", AgentAction.Rename("New")))
        assertTrue(h.core.methods.isEmpty())
    }

    /** No desktop document: the rename falls back to writing `whistl.name`, with no `doc.set`. */
    @Test
    fun aMissingDesktopDocumentFallsBackToTheLabel() = runTest {
        val labels = mapOf("herdr.space" to "sp1")
        val terminal = terminalJson("t1", labels = labels)
        val (h, id) = connected(desktop = null, terminals = listOf(terminal))
        h.core.terminals += terminalJson("t1", labels = labels)
        h.core.methods.clear()
        h.core.requests.clear()

        assertEquals(ActionResult.Done, h.agents.act(id, "t1", AgentAction.Rename("Fallback")))
        runCurrent()

        assertTrue(h.methodsNamed("doc.set").isEmpty())
        assertEquals(1, h.methodsNamed("doc.get").size)
        assertEquals("Fallback", h.requestsNamed("terminal.label").single().sentLabels().getValue("whistl.name").jsonPrimitive.content)
        val agent = h.agents.agents.value.single()
        assertEquals("Fallback", agent.displayName)
        assertEquals("Fallback", agent.agent.terminal.labels[Agent.NAME_LABEL])
    }

    /** A document with no tab holding the terminal: the rename falls back to the label, with no `doc.set`. */
    @Test
    fun aDocumentWithNoMatchingTabFallsBackToTheLabel() = runTest {
        val desktop = desktopDocJson(
            listOf(
                desktopSpaceJson(
                    "sp1",
                    "Alpha",
                    "/a",
                    tabs = listOf(tab("tb-other", "Other", desktopTerminalBlock("b1", "t-other"))),
                ),
            ),
        )
        val labels = mapOf("herdr.space" to "sp1")
        val terminal = terminalJson("t1", labels = labels)
        val (h, id) = connected(desktop, listOf(terminal))
        h.core.terminals += terminalJson("t1", labels = labels)
        h.core.methods.clear()
        h.core.requests.clear()

        assertEquals(ActionResult.Done, h.agents.act(id, "t1", AgentAction.Rename("Fallback")))
        runCurrent()

        assertEquals(desktop, h.core.desktop)
        assertTrue(h.methodsNamed("doc.set").isEmpty())
        assertEquals("Fallback", h.requestsNamed("terminal.label").single().sentLabels().getValue("whistl.name").jsonPrimitive.content)
        assertEquals("Fallback", h.agents.agents.value.single().displayName)
    }

    /** A `doc.get` error `not_found` is treated as no desktop tab: the label is written instead. */
    @Test
    fun aNotFoundDesktopReadFallsBackToTheLabel() = runTest {
        val labels = mapOf("herdr.space" to "sp1")
        val terminal = terminalJson("t1", labels = labels)
        val desktop = desktopDocJson(listOf(desktopSpaceJson("sp1", "Alpha", "/a")))
        val (h, id) = connected(desktop, listOf(terminal))
        h.core.terminals += terminalJson("t1", labels = labels)
        h.core.desktopReadFails = true
        h.core.desktopReadErrorKind = "not_found"
        h.core.methods.clear()
        h.core.requests.clear()

        assertEquals(ActionResult.Done, h.agents.act(id, "t1", AgentAction.Rename("Fallback")))
        runCurrent()

        assertTrue(h.methodsNamed("doc.set").isEmpty())
        assertEquals("Fallback", h.requestsNamed("terminal.label").single().sentLabels().getValue("whistl.name").jsonPrimitive.content)
        assertEquals("Fallback", h.agents.agents.value.single().displayName)
    }

    /** A lost connection while reading the desktop document reports offline and sends no label or document write. */
    @Test
    fun aTransportLostDuringTheReadIsOffline() = runTest {
        val terminal = terminalJson("t1", labels = mapOf("herdr.space" to "sp1"))
        val (h, id) = connected(simpleDesktop(), listOf(terminal))
        val remembered = h.agents.agents.value.single().agent.terminal
        h.core.desktopReadFailure = TransportLost("connection lost")
        h.core.methods.clear()
        h.core.requests.clear()

        assertEquals(TabRename.Offline, h.spaces.renameAgentTab(id, remembered, "New"))
        assertEquals(ActionResult.Offline, h.agents.act(id, "t1", AgentAction.Rename("New")))
        assertTrue(h.methodsNamed("doc.set").isEmpty())
        assertTrue(h.methodsNamed("terminal.label").isEmpty())
    }

    /** A lost connection while writing the desktop document also reports offline. */
    @Test
    fun aTransportLostDuringTheWriteIsOffline() = runTest {
        val terminal = terminalJson("t1", labels = mapOf("herdr.space" to "sp1"))
        val (h, id) = connected(simpleDesktop(), listOf(terminal))
        val remembered = h.agents.agents.value.single().agent.terminal
        h.core.beforeSet = { throw TransportLost("connection lost while writing") }
        h.core.methods.clear()
        h.core.requests.clear()

        assertEquals(TabRename.Offline, h.spaces.renameAgentTab(id, remembered, "New"))
        assertEquals(ActionResult.Offline, h.agents.act(id, "t1", AgentAction.Rename("New")))
        assertTrue(h.methodsNamed("terminal.label").isEmpty())
    }

    /** After a tab rename a non-blank `whistl.name` is cleared with `""`, and the tab name is what shows. */
    @Test
    fun aTabRenameClearsANonBlankWhistlName() = runTest {
        val labels = mapOf("herdr.space" to "sp1", "whistl.name" to "legacy")
        val terminal = terminalJson("t1", labels = labels)
        val (h, id) = connected(simpleDesktop(), listOf(terminal))
        h.core.terminals += terminalJson("t1", labels = labels)
        h.core.methods.clear()
        h.core.requests.clear()

        assertEquals(ActionResult.Done, h.agents.act(id, "t1", AgentAction.Rename("Desk")))
        runCurrent()

        val clear = h.requestsNamed("terminal.label").single()
        assertEquals("", clear.sentLabels().getValue("whistl.name").jsonPrimitive.content)
        val agent = h.agents.agents.value.single()
        assertEquals("", agent.agent.terminal.labels[Agent.NAME_LABEL])
        assertEquals("Desk", agent.displayName)
    }

    /** When clearing the leftover `whistl.name` fails, the rename already happened and still reports done. */
    @Test
    fun aFailedLabelClearAfterATabRenameStillReportsDone() = runTest {
        val labels = mapOf("herdr.space" to "sp1", "whistl.name" to "legacy")
        val terminal = terminalJson("t1", labels = labels)
        val (h, id) = connected(simpleDesktop(), listOf(terminal))
        // The terminal is not in the core's terminal list, so the label clear answers not_found.
        h.core.methods.clear()
        h.core.requests.clear()

        assertEquals(ActionResult.Done, h.agents.act(id, "t1", AgentAction.Rename("Desk")))
        runCurrent()

        assertEquals("Desk", h.agents.agents.value.single().displayName)
        assertEquals(simpleDesktop(tabName = "Desk"), h.core.desktop)
        assertEquals(1, h.methodsNamed("doc.set").size)
        assertEquals("", h.requestsNamed("terminal.label").single().sentLabels().getValue("whistl.name").jsonPrimitive.content)
    }

    /** A blank name is refused before any lookup or command, even when the terminal is known. */
    @Test
    fun aBlankRenameSendsNothing() = runTest {
        val terminal = terminalJson("t1", labels = mapOf("herdr.space" to "sp1"))
        val (h, id) = connected(simpleDesktop(), listOf(terminal))
        h.core.methods.clear()
        h.core.requests.clear()

        assertEquals(ActionResult.Failed(AgentAction.Rename("   ")), h.agents.act(id, "t1", AgentAction.Rename("   ")))
        assertTrue(h.core.methods.isEmpty())
        assertTrue(h.core.requests.isEmpty())
    }

    /** A tab rename with no `whistl.name` label does not write one. */
    @Test
    fun aTabRenameWithoutAWhistlLabelDoesNotWriteOne() = runTest {
        val terminal = terminalJson("t1", labels = mapOf("herdr.space" to "sp1"))
        val (h, id) = connected(simpleDesktop(), listOf(terminal))
        h.core.methods.clear()

        assertEquals(ActionResult.Done, h.agents.act(id, "t1", AgentAction.Rename("Desk")))

        assertFalse(h.core.methods.contains("terminal.label"))
        assertTrue(h.core.methods.contains("doc.set"))
    }
}
