package io.github.werlang.whistl.ui.agents

import io.github.werlang.whistl.data.FolderResolver
import io.github.werlang.whistl.data.PinnedAgents
import io.github.werlang.whistl.data.SpaceResult
import io.github.werlang.whistl.data.UnresolvableReason
import io.github.werlang.whistl.domain.AgentStatus
import io.github.werlang.whistl.domain.Clock
import io.github.werlang.whistl.support.FakeMachineConnector
import io.github.werlang.whistl.support.FakePins
import io.github.werlang.whistl.support.Fixtures
import io.github.werlang.whistl.support.StaticInstalled
import io.github.werlang.whistl.support.MainDispatcherRule
import io.github.werlang.whistl.support.RepoStack
import io.github.werlang.whistl.support.dataOf
import io.github.werlang.whistl.support.desktopDocJson
import io.github.werlang.whistl.support.desktopSpaceJson
import io.github.werlang.whistl.support.desktopTabJson
import io.github.werlang.whistl.support.eventLine
import io.github.werlang.whistl.support.eventsSnapshot
import io.github.werlang.whistl.support.foregroundJson
import io.github.werlang.whistl.support.snapshotPipe
import io.github.werlang.whistl.support.spaceJson
import io.github.werlang.whistl.support.spacesDocJson
import io.github.werlang.whistl.support.terminalJson
import io.github.werlang.whistl.ui.space.NewAgentBlock
import io.github.werlang.whistl.ui.spaces.FolderState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** The Agents list over the real agents repository, on the fake core's events snapshot (phase 4 r2, §12). */
@OptIn(ExperimentalCoroutinesApi::class)
class AgentsViewModelTest {

    @get:Rule
    val main = MainDispatcherRule()

    /** The desktop document that holds the space `web`, which the default test terminals' labels name. */
    private fun webDesktop(): JsonObject = desktopDocJson(
        listOf(desktopSpaceJson("web", "web", "/home/u/web")),
    )

    /** A stack with one connected machine (`mac`) and [terminals] in its events snapshot. */
    private suspend fun TestScope.listing(vararg terminals: JsonObject): Pair<RepoStack, AgentsViewModel> {
        val h = RepoStack(this)
        h.core.desktop = webDesktop()
        h.connector.eventsPipeFactory = { snapshotPipe(eventsSnapshot(1, terminals.toList())) }
        h.addMachine()
        runCurrent()
        val vm = AgentsViewModel(h.agents, h.machines, FakePins(), h.spaces, StaticInstalled())
        runCurrent()
        return h to vm
    }

    /** A stack whose desktop document is [desktop], with [terminals] in its events snapshot. */
    private suspend fun TestScope.listingWithDesktop(
        desktop: JsonObject,
        vararg terminals: JsonObject,
    ): Pair<RepoStack, AgentsViewModel> {
        val h = RepoStack(this)
        h.core.value = spacesDocJson(emptyList())
        h.core.desktop = desktop
        h.connector.eventsPipeFactory = { snapshotPipe(eventsSnapshot(1, terminals.toList())) }
        h.addMachine()
        runCurrent()
        val vm = AgentsViewModel(h.agents, h.machines, FakePins(), h.spaces, StaticInstalled())
        runCurrent()
        return h to vm
    }

    /** A desktop document with one space `gladcode2`, a tab `tb1`, and the folder the desktop document really has. */
    private fun gladcodeDesktop(tabName: String? = "Claude Code"): JsonObject =
        desktopDocJson(
            listOf(
                desktopSpaceJson(
                    "sp9aed68",
                    "gladcode2",
                    "/root",
                    listOf(desktopTabJson("tb1", tabName)),
                ),
            ),
        )

    /** With no agents, every chip counts zero, there are no rows, and the badge is hidden. */
    @Test
    fun anEmptyListHasNoRowsAndZeroCounts() = runTest {
        val (_, vm) = listing()

        val state = vm.state.value
        assertEquals(listOf(0, 0, 0, 0, 0), state.chips.map { it.count })
        assertTrue(state.rows.isEmpty())
        assertEquals(0, state.blockedCount)
    }

    /** New agent is a space's: with the whole list showing, there is nothing to offer (0.6.5). */
    @Test
    fun newAgentIsOfferedOnlyWhenTheListShowsOneSpace() = runTest {
        val (_, vm) = listing(terminalJson("t-bound"))

        assertNull("no space filter, no New agent", vm.state.value.newAgent)
        assertNull(vm.state.value.picker)
    }

    /** The list keeps naming the space it is filtered to even when that space has no agents (0.7.3). */
    @Test
    fun theFilteredSpacesNameIsKeptWhenItHasNoAgents() = runTest {
        val h = RepoStack(this)
        h.core.value = spacesDocJson(listOf(spaceJson("sp_a", "web", "/home/u/web")))
        h.connector.eventsPipeFactory = { snapshotPipe(eventsSnapshot(1, emptyList())) }
        val machineId = h.addMachine()
        runCurrent()

        val vm = AgentsViewModel(
            h.agents,
            h.machines,
            FakePins(),
            h.spaces,
            StaticInstalled(),
            MutableStateFlow<SpaceFilter?>(SpaceFilter(machineId, "sp_a")),
        )
        runCurrent()

        assertTrue(vm.state.value.rows.isEmpty())
        assertEquals("web", vm.state.value.filterName)
    }

    /**
     * A terminal whose doc space was closed leaves All/NeedsYou/Working/Idle and appears under NoSpace, matching the
     * desktop's membership instead of trusting an orphaned space label.
     */
    @Test
    fun aTerminalWhoseSpaceWasClosedMovesToNoSpaceInEveryOtherChip() = runTest {
        val h = RepoStack(this)
        h.core.desktop = desktopDocJson(listOf(desktopSpaceJson("sp_a", "web", "/home/u/web")))
        h.connector.eventsPipeFactory = {
            snapshotPipe(
                eventsSnapshot(1, listOf(terminalJson("t-1", status = "working", labels = mapOf("whistl.space" to "sp_a")))),
            )
        }
        val machineId = h.addMachine()
        runCurrent()
        val vm = AgentsViewModel(h.agents, h.machines, FakePins(), h.spaces, StaticInstalled())
        runCurrent()
        assertEquals(listOf("t-1"), vm.state.value.rows.map { it.address })
        assertEquals(1, vm.state.value.chips.first { it.filter == AgentsFilter.Working }.count)

        assertEquals(SpaceResult.Done("sp_a"), h.spaces.close(machineId, "sp_a"))
        runCurrent()

        val state = vm.state.value
        assertEquals(0, state.chips.first { it.filter == AgentsFilter.All }.count)
        assertEquals(0, state.chips.first { it.filter == AgentsFilter.Working }.count)
        assertEquals(0, state.chips.first { it.filter == AgentsFilter.NeedsYou }.count)
        assertEquals(0, state.chips.first { it.filter == AgentsFilter.Idle }.count)
        assertEquals(1, state.chips.first { it.filter == AgentsFilter.NoSpace }.count)
        vm.select(AgentsFilter.NoSpace)
        runCurrent()
        assertEquals(listOf("t-1"), vm.state.value.rows.map { it.address })
    }

    /** A terminal no space claims shows up only under its own chip: the list of agents is the spaces' (0.6.3). */
    @Test
    fun aTerminalNoSpaceClaimsIsOnlyUnderTheNoSpaceChip() = runTest {
        val (_, vm) = listing(
            terminalJson("t-bound"),
            terminalJson("t-bare", labels = emptyMap()),
        )

        val all = vm.state.value
        assertEquals("All shows the spaces' agents", listOf("t-bound"), all.rows.map { it.address })
        assertEquals(1, all.chips.first { it.filter == AgentsFilter.NoSpace }.count)

        vm.select(AgentsFilter.NoSpace)
        runCurrent()

        assertEquals(listOf("t-bare"), vm.state.value.rows.map { it.address })
    }

    /** Each chip counts what it shows; a finished blocked agent is not waiting for the user. */
    @Test
    fun theChipsCountTheirAgentsAndOneFilterIsSelectedAtATime() = runTest {
        val (_, vm) = listing(
            terminalJson("t-blocked", status = "blocked"),
            terminalJson("t-working", status = "working"),
            terminalJson("t-idle", status = "idle"),
            terminalJson("t-done", status = "done"),
            terminalJson("t-finished", state = "finished", status = "blocked"),
        )

        val state = vm.state.value
        // All, Needs you, Working, Idle, and the terminals no space claims. The finished one is counted nowhere: it has no
        // screen to open and nothing to send (0.7.3).
        assertEquals(listOf(4, 1, 1, 1, 0), state.chips.map { it.count })
        assertEquals(listOf(true, false, false, false, false), state.chips.map { it.selected })
        assertEquals(1, state.blockedCount)

        vm.select(AgentsFilter.NeedsYou)

        assertEquals(listOf("t-blocked"), vm.state.value.rows.map { it.address })
        assertEquals(listOf(false, true, false, false, false), vm.state.value.chips.map { it.selected })
    }

    /** The rows keep the screen's order: waiting first, then working, done, idle, then no status. A finished one is not a row. */
    @Test
    fun theRowsFollowTheAgentsScreenOrder() = runTest {
        val (_, vm) = listing(
            terminalJson("t-idle", status = "idle"),
            terminalJson("t-plain"),
            terminalJson("t-finished", state = "finished", status = "working"),
            terminalJson("t-working", status = "working"),
            terminalJson("t-blocked", status = "blocked"),
            terminalJson("t-done", status = "done"),
        )

        assertEquals(
            // What needs you first, then the live ones in the order the snapshot gave them (0.5.1). The finished terminal
            // is not in the list at all (0.7.3).
            listOf("t-blocked", "t-idle", "t-plain", "t-working", "t-done"),
            vm.state.value.rows.map { it.address },
        )
    }

    /** A row names the machine and its doc space and carries its status. */
    @Test
    fun aRowNamesTheMachineAndItsStatus() = runTest {
        val (_, vm) = listing(terminalJson("t-blocked", status = "blocked"))

        val row = vm.state.value.rows.single()
        assertEquals("mac", row.machineName)
        assertEquals("web", row.spaceName)
        assertEquals(AgentStatus.Blocked, row.status)
        assertTrue(row.waiting)
    }

    /**
     * The name comes from the desktop tab whose id the terminal carries, matched exactly. The core sends no name and the
     * dynamic title is ignored; a tab name with " / " in it stays whole, which the `where` string cannot promise.
     */
    @Test
    fun aTerminalInheritsItsExactDesktopTabName() = runTest {
        val terminal = terminalJson(
            "t-tab",
            name = null,
            labels = mapOf(
                "herdr.space" to "sp9aed68",
                "herdr.tab" to "tb1",
                "where" to "gladcode2 / Wrong / Name",
            ),
        )

        val (h, vm) = listingWithDesktop(gladcodeDesktop(tabName = "Fix / Deploy"), terminal)

        assertEquals(mapOf("tb1" to "Fix / Deploy"), h.spaces.groups().value.single().tabNames)
        val repoAgent = h.agents.agents.value.single()
        assertEquals("tb1", repoAgent.agent.terminal.labels["herdr.tab"])
        assertEquals("Fix / Deploy", repoAgent.tabName)
        assertEquals("gladcode2", vm.state.value.rows.single().spaceName)
        assertEquals("Fix / Deploy", vm.state.value.rows.single().name)
    }

    /** With no tab name in the document, `labels.where` gives the tab's name after the exact space prefix. */
    @Test
    fun aTerminalUsesTheWhereLabelWhenTheTabNameIsMissing() = runTest {
        val terminal = terminalJson(
            "t-where",
            name = null,
            labels = mapOf(
                "herdr.space" to "sp9aed68",
                "where" to "gladcode2 / Codex",
            ),
        )

        val (_, vm) = listingWithDesktop(gladcodeDesktop(tabName = null), terminal)

        assertEquals("Codex", vm.state.value.rows.single().name)
    }

    /** A Whistl Rename updates the space in herdr-app; the exact desktop tab id keeps the tab name whole. */
    @Test
    fun aRenamedSpaceUpdatesTheDocumentAndKeepsTheTabName() = runTest {
        val terminal = terminalJson(
            "t-where",
            name = null,
            labels = mapOf("herdr.space" to "sp9aed68", "herdr.tab" to "tb1", "where" to "gladcode2 / Fix / Deploy"),
        )
        val (h, vm) = listingWithDesktop(gladcodeDesktop(tabName = "Fix / Deploy"), terminal)
        val machineId = h.machines.machines().value.single().id

        assertEquals("Fix / Deploy", vm.state.value.rows.single().name)
        assertEquals(SpaceResult.Done("sp9aed68"), h.spaces.rename(machineId, "sp9aed68", "mine"))
        runCurrent()

        assertEquals("mine", vm.state.value.rows.single().spaceName)
        assertEquals("Fix / Deploy", vm.state.value.rows.single().name)
        val stored = h.core.desktop!!["spaces"]!!.jsonArray.single().jsonObject
        assertEquals("mine", stored.getValue("name").jsonPrimitive.content)
    }

    /** The top-level `where` some hc paths compose is accepted too, for the sample `hc ls` prints. */
    @Test
    fun aTerminalUsesTheTopLevelWhere() = runTest {
        val terminal = terminalJson(
            "t-where-top",
            name = null,
            labels = mapOf("herdr.space" to "sp9aed68"),
            where = "gladcode2 / OpenCode",
        )

        val (_, vm) = listingWithDesktop(gladcodeDesktop(tabName = null), terminal)

        assertEquals("OpenCode", vm.state.value.rows.single().name)
    }

    /** The desktop tab's name wins over a leftover `whistl.name` label, `where` and the started name. */
    @Test
    fun aDesktopTabNameWinsOverTheWhistlLabel() = runTest {
        val terminal = terminalJson(
            "t-named",
            name = null,
            labels = mapOf(
                "herdr.space" to "sp9aed68",
                "herdr.tab" to "tb1",
                "where" to "gladcode2 / Claude Code",
                "whistl.name" to "Deploy",
            ),
        )

        val (_, vm) = listingWithDesktop(gladcodeDesktop(), terminal)

        assertEquals("Claude Code", vm.state.value.rows.single().name)
    }

    /** The explicit name the core was given is preserved when no tab or where supplies one. */
    @Test
    fun anExplicitCoreNameIsPreserved() = runTest {
        val terminal = terminalJson(
            "t-core",
            name = "my terminal",
            labels = mapOf("herdr.space" to "sp9aed68"),
        )

        val (_, vm) = listingWithDesktop(gladcodeDesktop(tabName = null), terminal)

        assertEquals("my terminal", vm.state.value.rows.single().name)
    }

    /** Without any name, the core's `status.app` identifies the agent; nothing else is invented. */
    @Test
    fun aTerminalFallsBackToItsCoreAgent() = runTest {
        val terminal = terminalJson(
            "t-app",
            name = null,
            app = "codex",
            labels = mapOf("herdr.space" to "sp9aed68"),
        )

        val (_, vm) = listingWithDesktop(gladcodeDesktop(tabName = null), terminal)

        assertEquals("codex", vm.state.value.rows.single().name)
    }

    /**
     * A space with a blank stored folder enables New agent as soon as a live terminal in the space reports a `cwd`,
     * and blocks again with [FolderState.None] when no live terminal remains — reactively without recreating the model.
     */
    @Test
    fun blankFolderSpaceEnablesNewAgentWithLiveTerminalAndBlocksWithoutOne() = runTest {
        val h = RepoStack(this)
        h.core.value = spacesDocJson(listOf(spaceJson("sp_glad", "gladcode2", "")))
        h.connector.eventsPipeFactory = { snapshotPipe(eventsSnapshot(1, emptyList())) }
        val machineId = h.addMachine()
        runCurrent()

        val vm = AgentsViewModel(
            h.agents,
            h.machines,
            FakePins(),
            h.spaces,
            StaticInstalled(),
            MutableStateFlow<SpaceFilter?>(SpaceFilter(machineId, "sp_glad")),
        )
        runCurrent()

        assertFalse(vm.state.value.newAgent!!.enabled)
        assertEquals(NewAgentBlock.Folder(FolderState.None), vm.state.value.newAgent?.block)
        vm.openPicker()
        assertNull(vm.state.value.picker)

        val live = terminalJson("t-live", cwd = "/home/workspaces/x", labels = mapOf("whistl.space" to "sp_glad"))
        h.pushEvent(eventLine("created", "t-live", 2, live))
        runCurrent()

        assertTrue(vm.state.value.newAgent!!.enabled)
        assertNull(vm.state.value.newAgent?.block)
        vm.openPicker()
        assertNotNull(vm.state.value.picker)
        vm.closePicker()

        h.pushEvent(eventLine("removed", "t-live", 3, JsonObject(emptyMap())))
        runCurrent()

        assertFalse(vm.state.value.newAgent!!.enabled)
        assertEquals(NewAgentBlock.Folder(FolderState.None), vm.state.value.newAgent?.block)
    }

    /**
     * A pinned space with a locked folder uses its locked folder even when a live terminal is elsewhere: enabled when
     * the locked folder resolves, and blocked when the locked folder is unavailable rather than falling back to the live cwd.
     */
    @Test
    fun pinnedSpaceWithLockedFolderUsesLockedFolderDespiteLiveTerminalElsewhere() = runTest {
        val h = RepoStack(this)
        h.core.missingFolders += "/srv/missing"
        h.core.desktop = desktopDocJson(
            listOf(
                desktopSpaceJson(
                    "sp_pin_ok",
                    "pinned-ok",
                    "/Users/me",
                    extra = mapOf(
                        "spaces-plus" to JsonObject(
                            mapOf(
                                "pinned" to JsonPrimitive(true),
                                "locked_folder" to JsonPrimitive("/srv/locked"),
                            ),
                        ),
                    ),
                ),
                desktopSpaceJson(
                    "sp_pin_bad",
                    "pinned-bad",
                    "/Users/me",
                    extra = mapOf(
                        "spaces-plus" to JsonObject(
                            mapOf(
                                "pinned" to JsonPrimitive(true),
                                "locked_folder" to JsonPrimitive("/srv/missing"),
                            ),
                        ),
                    ),
                ),
            ),
        )
        h.connector.eventsPipeFactory = {
            snapshotPipe(
                eventsSnapshot(
                    1,
                    listOf(
                        terminalJson("t-1", cwd = "/home/workspaces/other", labels = mapOf("whistl.space" to "sp_pin_ok")),
                        terminalJson("t-2", cwd = "/home/workspaces/other", labels = mapOf("whistl.space" to "sp_pin_bad")),
                    ),
                ),
            )
        }
        val machineId = h.addMachine()
        runCurrent()

        val filter = MutableStateFlow<SpaceFilter?>(SpaceFilter(machineId, "sp_pin_ok"))
        val vm = AgentsViewModel(h.agents, h.machines, FakePins(), h.spaces, StaticInstalled(), filter)
        runCurrent()

        assertTrue(vm.state.value.newAgent!!.enabled)
        assertNull(vm.state.value.newAgent?.block)

        filter.value = SpaceFilter(machineId, "sp_pin_bad")
        runCurrent()

        assertFalse(vm.state.value.newAgent!!.enabled)
        assertEquals(
            NewAgentBlock.Folder(FolderState.Unavailable(UnresolvableReason.NotFound)),
            vm.state.value.newAgent?.block,
        )
    }

    /** An offline machine disables New agent with [NewAgentBlock.MachineOffline], beating live terminals and resolved folders. */
    @Test
    fun offlineMachineDisablesNewAgentAndBeatsLiveTerminal() = runTest {
        val h = RepoStack(this)
        h.core.value = spacesDocJson(listOf(spaceJson("sp_glad", "gladcode2", "")))
        h.connector.eventsPipeFactory = {
            snapshotPipe(
                eventsSnapshot(
                    1,
                    listOf(
                        terminalJson("t-live", cwd = "/home/workspaces/x", labels = mapOf("whistl.space" to "sp_glad")),
                    ),
                ),
            )
        }
        val machineId = h.addMachine()
        runCurrent()

        val vm = AgentsViewModel(
            h.agents,
            h.machines,
            FakePins(),
            h.spaces,
            StaticInstalled(),
            MutableStateFlow<SpaceFilter?>(SpaceFilter(machineId, "sp_glad")),
        )
        runCurrent()
        assertTrue(vm.state.value.newAgent!!.enabled)

        h.connector.script(FakeMachineConnector.Attempt.Unreachable)
        h.machines.reconnect(machineId)
        runCurrent()

        assertFalse(vm.state.value.newAgent!!.enabled)
        assertEquals(NewAgentBlock.MachineOffline, vm.state.value.newAgent?.block)
        vm.openPicker()
        assertNull(vm.state.value.picker)
    }

    /** New agent stays off while a stored folder probe is in flight, then enables reactively when the probe finishes. */
    @Test
    fun probeCompletionEnablesNewAgentWithoutRecreatingViewModel() = runTest {
        val h = RepoStack(this)
        h.core.value = spacesDocJson(listOf(spaceJson("sp_app", "app", "/srv/app")))
        h.core.probeFinishesAfterPolls = 2
        h.connector.eventsPipeFactory = { snapshotPipe(eventsSnapshot(1, emptyList())) }
        val machineId = h.addMachine()
        runCurrent()

        val vm = AgentsViewModel(
            h.agents,
            h.machines,
            FakePins(),
            h.spaces,
            StaticInstalled(),
            MutableStateFlow<SpaceFilter?>(SpaceFilter(machineId, "sp_app")),
        )
        runCurrent()

        assertFalse(vm.state.value.newAgent!!.enabled)
        assertEquals(NewAgentBlock.Folder(FolderState.NotChecked), vm.state.value.newAgent?.block)

        advanceTimeBy(FolderResolver.POLL_INTERVAL_MS)
        runCurrent()

        assertTrue(vm.state.value.newAgent!!.enabled)
        assertNull(vm.state.value.newAgent?.block)
    }

    /**
     * Builds the list from the recorded `events_snapshot_agent_status.json` fixture plus live `created` and `status`
     * events (both nested and flat object payloads) covering `working`, `idle`, `blocked`, and an unbound terminal, and
     * asserts that every chip's count equals the exact number of rows shown when that chip is selected.
     */
    @Test
    fun everyStatusChipCountMatchesItsFilteredRowsFromRealFixtureAndEvents() = runTest {
        val fixture = Fixtures.load("events_snapshot_agent_status.json")
        val snapshotTerminals = fixture.response
            .getValue("result").jsonObject
            .getValue("terminals").jsonArray
            .map { it.jsonObject }

        val h = RepoStack(this)
        h.core.desktop = desktopDocJson(
            listOf(desktopSpaceJson("sp_306e2132ff10df33", "web", "/home/u/web")),
        )
        h.connector.eventsPipeFactory = { snapshotPipe(eventsSnapshot(350, snapshotTerminals)) }
        h.addMachine()
        runCurrent()

        // Fixture already contains `t3s` (live, bound to `sp_306e2132ff10df33`, status = {"app":"claude-code","state":"idle"}).
        // Add live working, blocked, and unbound terminals via real created + status events.
        h.pushEvent(
            eventLine(
                "created",
                "t-work",
                351,
                terminalJson("t-work", status = null, labels = mapOf("whistl.space" to "sp_306e2132ff10df33")),
            ),
        )
        h.pushEvent(
            eventLine(
                "status",
                "t-work",
                352,
                buildJsonObject {
                    put("app", "codex")
                    put("state", "working")
                },
            ),
        )
        h.pushEvent(
            eventLine(
                "created",
                "t-block",
                353,
                terminalJson("t-block", status = null, labels = mapOf("whistl.space" to "sp_306e2132ff10df33")),
            ),
        )
        h.pushEvent(
            eventLine(
                "status",
                "t-block",
                354,
                buildJsonObject {
                    put(
                        "status",
                        buildJsonObject {
                            put("app", "claude-code")
                            put("state", "blocked")
                        },
                    )
                },
            ),
        )
        h.pushEvent(
            eventLine(
                "created",
                "t-done",
                355,
                terminalJson("t-done", status = null, labels = mapOf("whistl.space" to "sp_306e2132ff10df33")),
            ),
        )
        h.pushEvent(
            eventLine(
                "status",
                "t-done",
                356,
                buildJsonObject {
                    put("app", "claude-code")
                    put("state", " DONE ")
                },
            ),
        )
        h.pushEvent(
            eventLine(
                "created",
                "t-unbound",
                357,
                terminalJson("t-unbound", status = "working", labels = emptyMap()),
            ),
        )
        runCurrent()

        val pins = FakePins()
        pins.toggle(io.github.werlang.whistl.data.PinnedAgents.key("m1", "t-done"))
        val vm = AgentsViewModel(h.agents, h.machines, pins, h.spaces, StaticInstalled())
        runCurrent()

        // Fixture contains `t3s` (live, bound, idle) and `t40` (live, unbound, plain); plus our 4 created terminals.
        val expectedByFilter = mapOf(
            AgentsFilter.All to 4,
            AgentsFilter.NeedsYou to 1,
            AgentsFilter.Working to 1,
            AgentsFilter.Idle to 1,
            AgentsFilter.NoSpace to 2,
        )
        for (chip in AgentsFilter.entries) {
            vm.select(chip)
            runCurrent()
            val state = vm.state.value
            val chipCount = state.chips.first { it.filter == chip }.count
            assertEquals("chip $chip expected count", expectedByFilter.getValue(chip), chipCount)
            assertEquals("chip $chip count must match visible rows", chipCount, state.rows.size)
        }

        // Pin and attention ordering are unaffected by chip counts: pinned `t-done` stays first, followed by blocked `t-block`.
        vm.select(AgentsFilter.All)
        runCurrent()
        assertEquals(listOf("t-done", "t-block"), vm.state.value.rows.take(2).map { it.address })
    }

    /**
     * Regression: concurrent `working` agents (one pinned, two unpinned) receiving interleaved bursts of `title`,
     * `foreground`, `turn`, `keep`, `labels`, and repeated `status = working` pings while the clock advances keep a
     * 100% stable row order, and attention transitions (`blocked`, `error`) promote within the unpinned group.
     */
    @Test
    fun activeAgentsKeepStableOrderAcrossMetadataChurnAndPromoteOnAttention() = runTest {
        var now = 1_000L
        val h = RepoStack(this, clock = Clock { now })
        h.core.desktop = webDesktop()
        h.connector.eventsPipeFactory = {
            snapshotPipe(
                eventsSnapshot(
                    seq = 1,
                    terminals = listOf(
                        terminalJson("t-pin", status = "working"),
                        terminalJson("t-a", status = "working"),
                        terminalJson("t-b", status = "working"),
                    ),
                ),
            )
        }
        val machineId = h.addMachine()
        runCurrent()

        val pins = FakePins()
        pins.toggle(PinnedAgents.key(machineId, "t-pin"))
        val vm = AgentsViewModel(h.agents, h.machines, pins, h.spaces, StaticInstalled())
        runCurrent()

        val expectedOrder = listOf("t-pin", "t-a", "t-b")
        assertEquals(expectedOrder, vm.state.value.rows.map { it.address })

        var seq = 2L
        val bursts = listOf(
            eventLine("title", "t-b", seq++, dataOf("title" to JsonPrimitive("⠋ step 1"))),
            eventLine("foreground", "t-a", seq++, dataOf("foreground" to foregroundJson(11L, "cargo", listOf("cargo", "test")))),
            eventLine("turn", "t-b", seq++, dataOf("turn" to JsonPrimitive(3))),
            eventLine("keep", "t-pin", seq++, dataOf("keep" to JsonPrimitive(true))),
            eventLine("labels", "t-b", seq++, dataOf("labels" to JsonObject(mapOf("whistl.space" to JsonPrimitive("web"), "tag" to JsonPrimitive("x"))))),
            eventLine("status", "t-b", seq++, dataOf("status" to JsonPrimitive("working"))),
            eventLine("status", "t-a", seq++, dataOf("status" to JsonPrimitive("working"))),
            eventLine("title", "t-pin", seq++, dataOf("title" to JsonPrimitive("⠙ step 2"))),
        )

        for (line in bursts) {
            now += 100L
            h.pushEvent(line)
            runCurrent()
            assertEquals(expectedOrder, vm.state.value.rows.map { it.address })
        }

        // Unpinned t-b becomes blocked -> rises to top of unpinned group, pinned stays first.
        now += 100L
        h.pushEvent(eventLine("status", "t-b", seq++, dataOf("status" to JsonPrimitive("blocked"))))
        runCurrent()
        assertEquals(listOf("t-pin", "t-b", "t-a"), vm.state.value.rows.map { it.address })

        // Unpinned t-a enters error -> both t-a and t-b are in attention band, newer t-a leads t-b, pinned stays first.
        now += 100L
        h.pushEvent(eventLine("status", "t-a", seq++, dataOf("status" to JsonPrimitive("error"))))
        runCurrent()
        assertEquals(listOf("t-pin", "t-a", "t-b"), vm.state.value.rows.map { it.address })
    }
}
